using System.Security.Cryptography;

namespace AirYoke.Bridge.Link;

/// <summary>协议九附加字段。日志和诊断禁止包含认证材料。</summary>
public sealed record LinkProof(byte Kind, byte Route, int Generation, int Echo, byte[] Tag)
{
    public const int TagSize = 32;
    public override string ToString() => $"LinkProof({Kind}, {Route}, {Generation}, {Echo})";
    public bool Equals(LinkProof? other) =>
        other != null && Kind == other.Kind && Route == other.Route && Generation == other.Generation &&
        Echo == other.Echo && CryptographicOperations.FixedTimeEquals(Tag, other.Tag);
    public override int GetHashCode() => HashCode.Combine(Kind, Route, Generation, Echo);
}

/// <summary>仅认证帧，握手、链路权限、序号与时效检查由会话层独立执行。</summary>
public sealed class LinkSeal
{
    private readonly byte[] _key;
    private static readonly byte[] Placeholder = new byte[LinkProof.TagSize];
    private const int Trailer = LinkProof.TagSize + sizeof(ushort);

    public LinkSeal(byte[] key)
    {
        if (key.Length != LinkProof.TagSize) throw new ArgumentException("会话密钥长度不符", nameof(key));
        _key = (byte[])key.Clone();
    }

    public Protocol.State Sign(in Protocol.State state, byte kind, byte route, int generation, int echo)
    {
        var proof = new LinkProof(kind, route, generation, echo, Placeholder);
        Span<byte> packet = stackalloc byte[Protocol.MaxStateSize];
        Protocol.EncodeState(state with { Proof = proof }, packet);
        return state with { Proof = proof with { Tag = HMACSHA256.HashData(_key, packet[..^Trailer]) } };
    }

    public Protocol.Telemetry Sign(in Protocol.Telemetry telemetry, byte kind, byte route, int generation, int echo)
    {
        var proof = new LinkProof(kind, route, generation, echo, Placeholder);
        Span<byte> packet = stackalloc byte[Protocol.MaxTelemetrySize];
        Protocol.EncodeTelemetry(telemetry with { Proof = proof }, packet);
        return telemetry with { Proof = proof with { Tag = HMACSHA256.HashData(_key, packet[..^Trailer]) } };
    }

    public bool Verify(in Protocol.State state)
    {
        if (state.Proof?.Tag.Length != LinkProof.TagSize) return false;
        Span<byte> packet = stackalloc byte[Protocol.MaxStateSize];
        Protocol.EncodeState(state, packet);
        return Verify(packet[..^Trailer], state.Proof.Tag);
    }

    public bool Verify(in Protocol.Telemetry telemetry)
    {
        if (telemetry.Proof?.Tag.Length != LinkProof.TagSize) return false;
        Span<byte> packet = stackalloc byte[Protocol.MaxTelemetrySize];
        Protocol.EncodeTelemetry(telemetry, packet);
        return Verify(packet[..^Trailer], telemetry.Proof.Tag);
    }

    private bool Verify(ReadOnlySpan<byte> prefix, ReadOnlySpan<byte> tag)
    {
        Span<byte> expected = stackalloc byte[LinkProof.TagSize];
        HMACSHA256.HashData(_key, prefix, expected);
        return CryptographicOperations.FixedTimeEquals(expected, tag);
    }
}
