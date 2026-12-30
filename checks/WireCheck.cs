using AirYoke.Bridge;
using AirYoke.Bridge.Link;

namespace AirYoke;

internal static class WireCheck
{
    internal static void Run()
    {
        static void Check(bool ok) { if (!ok) throw new InvalidOperationException("双路协议校验失败"); }
        var seal = new LinkSeal(System.Security.Cryptography.RandomNumberGenerator.GetBytes(32));
        var other = new LinkSeal(System.Security.Cryptography.RandomNumberGenerator.GetBytes(32));
        var plain = new Protocol.State(999, 0x85, -2205, 32767, 703, 14599, 0, 0, 1234567, 18);
        var signed = seal.Sign(plain, 4, 1, 7, 910);
        var frame = new byte[Protocol.MaxStateSize];
        Check(Protocol.EncodeState(signed, frame) == 88 && frame[2] == 9);
        Check(Protocol.TryDecodeState(frame, out var state) && state == signed && seal.Verify(state));
        Check(!seal.Verify(plain) && !other.Verify(state));
        Check(!seal.Verify(state with { Seq = 998 }) && !seal.Verify(state with { Throttle = 0 }));
        Check(!seal.Verify(state with { Proof = state.Proof! with { Generation = 8 } }));
        Check(!seal.Verify(state with { Proof = state.Proof! with { Route = 2 } }));
        var legacy = new byte[Protocol.StateSize];
        Check(Protocol.EncodeState(plain, legacy) == 46 && legacy[2] == 8);
        for (int cut = 1; cut < frame.Length; cut++)
        {
            Check(!Protocol.TryDecodeState(frame.AsSpan(0, cut), out _));
            var decoder = new StateStreamDecoder();
            var list = new List<Protocol.State>();
            decoder.Feed(frame.AsSpan(0, cut), list.Add);
            Check(list.Count == 0);
            decoder.Feed(frame.AsSpan(cut), list.Add);
            Check(list.Count == 1 && list[0] == signed);
        }
        var corrupt = frame.ToArray();
        corrupt[12] ^= 1;
        var mixed = new List<Protocol.State>();
        new StateStreamDecoder().Feed([31, 2, .. corrupt, .. legacy, .. frame, .. legacy], mixed.Add);
        Check(mixed.SequenceEqual(new[] { plain, signed, plain }));
        var reply = seal.Sign(default(Protocol.Telemetry) with { Aoa = float.NaN, AckSeq = 99 }, 4, 1, 8, 333);
        var packet = new byte[Protocol.MaxTelemetrySize];
        Check(Protocol.EncodeTelemetry(reply, packet) == 164 && packet[2] == 9);
        Check(Protocol.TryDecodeTelemetry(packet, out var echo) && seal.Verify(echo));
        Check(!seal.Verify(echo with { AckSession = 11 }));
        Console.WriteLine("双路协议检查通过，兼容协议八，支持混合拆包、认证与篡改拒收");
    }
}
