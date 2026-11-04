namespace AirYoke.Bridge.Link;

/// <summary>只有经过探测的一个会话可操纵；保活不能刷新过期控制。</summary>
public sealed class InputGate
{
    private readonly Queue<int> _retired = new();
    private int _session, _seq, _offset;
    private long _lastAt;
    private string _source = "";
    public Protocol.State Last { get; private set; }
    public string Source => _source;
    public long LastAt => _lastAt;
    public long Rejected { get; private set; }

    public bool Accept(string source, Protocol.State state, long now)
    {
        bool probe = (state.Flags & Protocol.FlagLinkProbe) != 0;
        if (state.Session == 0 || state.ControlAgeMs > 200 && !probe && (state.Flags & Protocol.FlagRelease) == 0)
            return Reject();
        bool expired = _session != 0 && now - _lastAt > 500;
        if (_session != state.Session || _source != source || expired)
        {
            if (_session != 0 && !expired || !probe || _retired.Contains(state.Session)) return Reject();
            if (_session == state.Session) return Reject();
            if (_session != 0)
            {
                _retired.Enqueue(_session);
                if (_retired.Count > 64) _retired.Dequeue();
            }
            _session = state.Session;
            _source = source;
            _seq = unchecked(state.Seq - 1);
            _offset = unchecked((int)now - state.TimestampMs);
        }
        if (unchecked(state.Seq - _seq) <= 0) return Reject();
        int offset = unchecked((int)now - state.TimestampMs);
        _offset = Math.Min(_offset, offset);
        // 只估算相对本会话最小传输时间的额外积压，不冒充单向延迟。
        if ((long)offset - _offset > 150) return Reject();
        _seq = state.Seq;
        _lastAt = now;
        if (state.SampleAgeMs > 100)
            state = state with { Flags = (byte)(state.Flags & ~Protocol.FlagYokeEnabled), Elevator = 0, Aileron = 0 };
        Last = state;
        return true;
    }
    private bool Reject() { Rejected++; return false; }
}
