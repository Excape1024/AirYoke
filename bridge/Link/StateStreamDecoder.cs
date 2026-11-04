namespace AirYoke.Bridge.Link;

/// <summary>有界字节流解析；坏字节逐个跳过，适用于 TCP 和蓝牙。</summary>
public sealed class StateStreamDecoder
{
    private readonly byte[] _pending = new byte[Protocol.StateSize];
    private int _count;
    public void Feed(ReadOnlySpan<byte> bytes, Action<Protocol.State> receive)
    {
        foreach (byte value in bytes)
        {
            _pending[_count++] = value;
            if (_count < _pending.Length) continue;
            if (Protocol.TryDecodeState(_pending, out var state))
            {
                _count = 0;
                receive(state);
            }
            else
            {
                Array.Copy(_pending, 1, _pending, 0, --_count);
            }
        }
    }
}
