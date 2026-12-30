namespace AirYoke.Bridge.Link;

/// <summary>
/// 仍由 InputGate 维护唯一的操纵序号、控制年龄和会话时钟。备用探测完全独立，
/// 不能保活操纵、改变时间基准或确认飞机指令。调用方持有同一把锁。
/// </summary>
internal sealed class ContinuityGate
{
    internal const string Bt = "蓝牙", Adb = "ADB 有线", Usb = "USB 网络共享";
    internal const int Offer = 0x41594339, Support = 0x43594139;
    internal const byte Enroll = 1, Beat = 2, Claim = 3, Control = 4, Warming = 5;
    private readonly InputGate _input = new();
    private readonly Path[] _paths = [new(),new(),new(),new()];
    private LinkSeal? _seal;
    private long _rejected;
    private bool _offered;
    public int Generation { get; private set; }
    public Protocol.State Last => _input.Last;
    public long LastAt => _input.LastAt;
    public string Source => _input.Source;
    public long Rejected => _rejected + _input.Rejected;
    public bool Paired => _seal != null;
    public static byte Route(string source) => source switch { Bt => 1, Adb => 2, Usb => 3, _ => 0 };

    // 只有该通道确实收到了最近的两次回包，才允许申请操纵权。
    private sealed class Path
    {
        internal Protocol.State Probe;
        internal bool Pending;
        internal long At;
        internal int Confirmed;
        internal int LastEcho;
        private readonly (int Seq, long At, bool Used)[] _sent = new (int, long, bool)[16];
        private int _cursor;
        internal void Sent(int seq, long now) => _sent[_cursor++ & 15] = (seq, now, true);
        internal bool Recent(int echo, long now) =>
            Array.Exists(_sent, row => row.Used && row.Seq == echo && now - row.At is >= 0 and <= 150);
        internal void Reset()
        {
            Pending = false; Confirmed = 0; Probe = default;
            Array.Clear(_sent);
        }
    }

    private static bool Neutral(in Protocol.State s) =>
        (s.Flags & (Protocol.FlagLinkProbe | Protocol.FlagYokeEnabled | Protocol.FlagThrottleEngaged | Protocol.FlagRelease)) ==
        Protocol.FlagLinkProbe && s.Elevator == 0 && s.Aileron == 0 && s.Steering == 0 &&
        s.Rudder == 0 && s.Throttle == 0 && s.Buttons == 0 && s.Aux == 0 && s.Command == 0;

    private bool Reject() { _rejected++; return false; }
    private void ClearPaths() { foreach (var path in _paths) path.Reset(); }

    public bool Accept(string source, Protocol.State s, long now)
    {
        bool expired = Last.Session == 0 || now - LastAt > Protocol.SessionLimitMs;
        byte route = Route(source);
        if (s.Proof is not { } proof)
        {
            if (!expired && Paired) return Reject();
            if (!_input.Accept(source, s, now)) return false;
            if (expired) { _seal = null; Generation = 0; ClearPaths(); }
            _offered = source == Bt && Neutral(s) && s.RequestId == Offer;
            return true;
        }
        if (expired || s.Session != Last.Session || route == 0 || proof.Route != route ||
            proof.Tag.Length != 32) return Reject();

        // 仅接受已协商、系统认证加密的 RFCOMM 通道提交的一次性密钥。
        // 不把密钥交给快照、遥测或记录器。其他链路仅传认证标签。
        var frame = s with { Proof = null };
        if (proof.Kind == Enroll)
        {
            if (source != Bt || source != Source || !Neutral(s) || proof.Generation != 0 ||
                !_offered || Paired || proof.Tag.All(b => b == 0)) return Reject();
            if (!_input.Accept(source, frame, now)) return false;
            _seal = new LinkSeal(proof.Tag);
            _offered = false;
            return true;
        }
        if (_seal == null || !_seal.Verify(s)) return Reject();

        var path = _paths[route];
        if (proof.Kind == Beat)
        {
            if (source == Source || proof.Generation != Generation || !Neutral(s) ||
                path.Probe.Session != 0 && unchecked(s.Seq - path.Probe.Seq) <= 0 ||
                !_input.FreshTimestamp(s.TimestampMs, now)) return Reject();
            bool returned = path.Recent(proof.Echo, now) &&
                (path.Confirmed == 0 || unchecked(proof.Echo - path.LastEcho) > 0);
            path.LastEcho = proof.Echo;
            path.Confirmed = returned && now - path.At <= 240 ? Math.Min(3, path.Confirmed + 1) : 0;
            path.At = now;
            path.Probe = frame;
            path.Pending = true;
            return false;
        }
        if ((s.Flags & Protocol.FlagLinkProbe) != 0) return Reject();
        if (source == Source)
        {
            // 第一次交接的回执可能丢失。相同代次的新帧仍需通过全局序号检查。
            if (proof.Kind is not (Control or Claim) || proof.Generation != Generation) return Reject();
            return _input.Accept(source, frame, now);
        }
        if (proof.Kind != Claim || proof.Generation != unchecked(Generation + 1) ||
            path.Confirmed < 2 || unchecked(s.Seq - path.Probe.Seq) <= 0 || now - path.At > 200 || !path.Recent(proof.Echo, now) ||
            s.Aircraft != Last.Aircraft || (Last.Flags & (Protocol.FlagLinkProbe | Protocol.FlagRelease)) != 0 ||
            (s.Flags & Protocol.FlagRelease) != 0 ||
            now - LastAt + Last.ControlAgeMs > Protocol.ControlLimitMs ||
            !_input.FreshTimestamp(s.TimestampMs, now)) return Reject();
        if (!_input.Accept(source, frame, now, transfer: true)) return false;
        Generation = proof.Generation;
        ClearPaths();
        return true;
    }

    public Protocol.Telemetry? Reply(string source, Protocol.Telemetry raw, long now)
    {
        if (Last.Session == 0 || now - LastAt > Protocol.SessionLimitMs) return null;
        bool owner = Source == source;
        byte route = Route(source);
        var path = _paths[route];
        if (!owner && (_seal == null || !path.Pending || now - path.At > 150)) return null;
        var accepted = owner ? Last : path.Probe;
        var reply = raw with
        {
            AckSession = accepted.Session, AckSeq = accepted.Seq,
            EchoTimestampMs = accepted.TimestampMs,
            AckRequestId = owner ? (_offered ? Support : accepted.RequestId) : 0, Proof = null
        };
        if (_seal == null) return reply;
        if (!owner)
        {
            path.Pending = false;
            path.Sent(reply.Seq, now);
        }
        // 手机与电脑都确认备用链路已就绪，避免在丢回包时单边误判。
        byte kind = owner ? Control : path.Confirmed >= 2 ? Beat : Warming;
        return _seal.Sign(reply, kind, route, Generation, accepted.Seq);
    }
}
