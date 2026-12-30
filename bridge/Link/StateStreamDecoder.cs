using System.Buffers.Binary;

namespace AirYoke.Bridge.Link;

/// <summary>TCP 和蓝牙共用有界解析器。按帧头选长度，半个协议九包绝不作为协议八提交。</summary>
public sealed class StateStreamDecoder
{
    private readonly byte[] _pending = new byte[Protocol.MaxStateSize];
    private int _count;
    public void Feed(ReadOnlySpan<byte> bytes, Action<Protocol.State> receive)
    {
        foreach (byte value in bytes)
        {
            _pending[_count++] = value;
            while (_count >= Protocol.StateSize)
            {
                bool dual = BinaryPrimitives.ReadUInt16LittleEndian(_pending) == Protocol.Magic &&
                    _pending[2] == Protocol.DualVersion;
                int length = dual ? Protocol.MaxStateSize : Protocol.StateSize;
                if (_count < length) break;
                bool valid = Protocol.TryDecodeState(_pending.AsSpan(0, length), out var state);
                int consumed = valid ? length : 1;
                _count -= consumed;
                if (_count > 0) Array.Copy(_pending, consumed, _pending, 0, _count);
                if (valid) receive(state);
            }
        }
    }
}
