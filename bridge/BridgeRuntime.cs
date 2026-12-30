using AirYoke.Bridge.Link;
using AirYoke.Bridge.Sim;
using System.Collections.Concurrent;

namespace AirYoke.Bridge;

public sealed record BridgeSnapshot(string Status, string Channel, string Bluetooth, string Remote,
    bool LinkUp, bool SimUp, bool DryRun, double Rate, long Received, long Rejected,
    long InputAge, Protocol.State State, Protocol.Telemetry Telemetry);

/// <summary>界面只读快照；通信、模拟器和日志都不依赖界面线程。</summary>
public sealed class BridgeRuntime : IAsyncDisposable
{
    private readonly object _gateLock = new();
    private readonly ContinuityGate _gate = new();
    private IncidentRecorder? _recorder;
    private volatile bool _paired;
    private long _telemetryAt;
    private Protocol.Telemetry _lastRead;
#if AIRYOKE_CHECKS
    internal void TestReceive(string source, Protocol.State state) => Receive(source, state);
    internal Action<string, Protocol.Telemetry>? TestFeedback { get; init; }
    internal ISimOutput? TestSim { get; init; }
#endif
    private readonly CancellationTokenSource _stop = new();
    private readonly ConcurrentQueue<string> _logs = new();
    private readonly bool _dryRun, _bluetoothEnabled, _wiredEnabled, _startAdb;
    private ISimOutput? _sim;
    internal string TouchReadback => _sim is SimConnectOutput sim ? sim.TouchReadback() : "";
    private Task? _task;
    private long _received;
    private long? _lastAdbGapLog;
    private int _forceFeedback;
    private BridgeSnapshot _snapshot;
    public BridgeSnapshot Snapshot => Volatile.Read(ref _snapshot);
    public string[] Logs => _logs.ToArray();

    public BridgeRuntime(bool dryRun = false, bool bluetoothEnabled = true, bool wiredEnabled = true, bool startAdb = true)
    {
        _dryRun = dryRun; _bluetoothEnabled = bluetoothEnabled; _wiredEnabled = wiredEnabled; _startAdb = startAdb;
        _snapshot = new("准备连接", "尚未连接", "准备启动", "等待手机", false, false, dryRun, 0, 0, 0, 0, default, default);
    }
    public void Start() { _task ??= Task.Run(Run); }
    private void Log(string text)
    {
        _logs.Enqueue($"{DateTime.Now:HH:mm:ss}  {text}");
        while (_logs.Count > 300) _logs.TryDequeue(out _);
    }
    private void Receive(string source, Protocol.State state)
    {
        lock (_gateLock)
        {
            var previous = _gate.Last;
            var priorSource = _gate.Source;
            long now = Environment.TickCount64;
            long gap = now - _gate.LastAt;
            // 交接检查不能绕过当前的机模、回读和油门联锁。
            if (state.Proof?.Kind == ContinuityGate.Claim && source != priorSource)
            {
                var t = _lastRead;
                long age = now - _telemetryAt;
                if (age is < 0 or > Protocol.ControlLimitMs || _sim?.IsConnected != true ||
                    (t.SystemFlags & 1) == 0 || t.Aircraft != state.Aircraft ||
                    (t.EngineFlags & 16) != 0 || state.ThrottleEngaged &&
                    ((t.SystemFlags & Protocol.SystemThrottleRearm) != 0 ||
                    state.Aircraft != AircraftProfile.Generic &&
                    ((t.EngineFlags & 5) != 5 || t.EngineAgeMs + age >= 500))) return;
            }
            if (!_gate.Accept(source, state, now)) return;
            _paired = _gate.Paired;
            bool transferred = previous.Session == state.Session && source != priorSource;
            if (transferred)
            {
                Log($"操纵权已从 {priorSource} 切换到 {source}，代次 {_gate.Generation}，有效帧间隔 {gap} ms。");
                _recorder?.Trigger(now, $"主备交接 {priorSource} → {source}");
            }
            if (state.Proof?.Kind == ContinuityGate.Enroll)
                Log("双链路会话已建立，等待备用通道双向确认。");
            Interlocked.Increment(ref _received);
            state = _gate.Last;
            if (source == "ADB 有线")
            {
                if (previous.Session != state.Session)
                    Log("ADB 会话已确认，等待手机提交新的操纵状态。");
                else if (previous.ThrottleEngaged && gap + previous.ControlAgeMs > Protocol.ControlLimitMs &&
                    (!_lastAdbGapLog.HasValue || now - _lastAdbGapLog.Value >= 2000))
                {
                    _lastAdbGapLog = now;
                    Log($"ADB 油门输入过期，连续有效帧间隔 {gap} ms，前帧到达时已用 {previous.ControlAgeMs} ms。");
                }
            }
            if ((state.Flags & Protocol.FlagLinkProbe) == 0)
            {
                if (_sim is SimConnectOutput output)
                    output.ApplyControl(state, ContinuityGate.Route(source), _gate.Generation);
                else _sim?.Apply(state);
            }
            if (transferred || previous.RequestId != state.RequestId || previous.Flags != state.Flags ||
                (state.Flags & Protocol.FlagLinkProbe) != 0) Interlocked.Exchange(ref _forceFeedback, 1);
        }
    }
    private async Task Run()
    {
        using var udp = new UdpServer(s => Receive("USB 网络共享", s), Log);
        using var tcp = new TcpServer(s => Receive("ADB 有线", s), Log);
        using var bt = new BluetoothServer(s => Receive("蓝牙", s), Log);
        using var adb = new AdbReverse(Log, () => tcp.Connected ||
            Snapshot.LinkUp && !(Snapshot.Channel == ContinuityGate.Bt && _paired));
        using var recorder = !_dryRun && Environment.GetEnvironmentVariable("AIRYOKE_INCIDENTS") != "0"
            ? new IncidentRecorder(Log) : null;
        _recorder = recorder;
        using var archive = !_dryRun && Environment.GetEnvironmentVariable("AIRYOKE_LANDINGS") != "0"
            ? new LandingArchive(Log) : null;
        using ISimOutput sim =
#if AIRYOKE_CHECKS
            TestSim ??
#endif
            (_dryRun ? new DryRunOutput() : new SimConnectOutput(Log)
        {
            Landing = archive == null ? null : new LandingFeed(archive.Queue, Log)
        });
        _sim = sim;
        try
        {
            if (_bluetoothEnabled) bt.Start();
            if (_wiredEnabled) { udp.Start(); tcp.Start(); if (_startAdb) adb.Start(); }
            long lastRetry = -5000, lastFeedback = 0, rateAt = Environment.TickCount64, rateCount = 0;
            int seq = 0;
            double rate = 0;
            var telemetry = sim.BuildTelemetry(seq++);
            while (!_stop.IsCancellationRequested)
            {
                long now = Environment.TickCount64;
                if (sim is SimConnectOutput real && !real.IsConnected && now - lastRetry >= 5000)
                { lastRetry = now; real.Connect(); }
                Protocol.State state; string source; long inputAt, rejected;
                lock (_gateLock) { state = _gate.Last; source = _gate.Source; inputAt = _gate.LastAt; rejected = _gate.Rejected; }
                bool up = state.Session != 0 && now - inputAt <= Protocol.SessionLimitMs;
                bool urgentFeedback = Interlocked.Exchange(ref _forceFeedback, 0) != 0;
                if (now - lastFeedback >= 20 || urgentFeedback)
                {
                    lastFeedback = now;
                    var raw = sim.BuildTelemetry(seq++);
                    Protocol.Telemetry? btAck, adbAck, udpAck;
                    lock (_gateLock)
                    {
                        // 同一轮的三份回执只确认各自的实际输入，备用回执不进入座舱快照。
                        if (_gate.Last.Session != state.Session || _gate.Last.Seq != state.Seq)
                        {
                            Interlocked.Exchange(ref _forceFeedback, 1);
                            continue;
                        }
                        _lastRead = raw;
                        _telemetryAt = now;
                        btAck = _gate.Reply(ContinuityGate.Bt, raw, now);
                        adbAck = _gate.Reply(ContinuityGate.Adb, raw, now);
                        udpAck = _gate.Reply(ContinuityGate.Usb, raw, now);
                    }
                    telemetry = (source switch
                    {
                        ContinuityGate.Bt => btAck, ContinuityGate.Adb => adbAck, _ => udpAck
                    } ?? raw) with { Proof = null };
                    if (btAck.HasValue) bt.SendTelemetry(btAck.Value);
                    if (adbAck.HasValue) tcp.SendTelemetry(adbAck.Value);
                    if (udpAck.HasValue) udp.SendTelemetry(udpAck.Value);
#if AIRYOKE_CHECKS
                    if (btAck.HasValue) TestFeedback?.Invoke(ContinuityGate.Bt, btAck.Value);
                    if (adbAck.HasValue) TestFeedback?.Invoke(ContinuityGate.Adb, adbAck.Value);
                    if (udpAck.HasValue) TestFeedback?.Invoke(ContinuityGate.Usb, udpAck.Value);
#endif
                    recorder?.Sample(now, source, state, telemetry,
                        inputAgeMs: state.Session == 0 ? -1 : Math.Max(0, now - inputAt), rejected: rejected);
                }
                long count = Interlocked.Read(ref _received);
                if (now - rateAt >= 1000) { rate = (count - rateCount) * 1000.0 / (now - rateAt); rateCount = count; rateAt = now; }
                bool simUp = sim.IsConnected && (telemetry.SystemFlags & 1) != 0;
                string status = _dryRun ? "空转诊断 · 不操纵飞机" : !up ? "等待手机连接" : !simUp ? "手机已连接 · 等待模拟器" : "连接已就绪";
                Volatile.Write(ref _snapshot, new(status, up ? source : "尚未连接", _bluetoothEnabled ? bt.Status : "已关闭蓝牙监听",
                    source == "蓝牙" ? bt.Remote : source, up, simUp, _dryRun, rate, count, rejected,
                    state.Session == 0 ? -1 : now - inputAt, state, telemetry));
                await Task.Delay(4, _stop.Token).ConfigureAwait(false);
            }
        }
        catch (OperationCanceledException) when (_stop.IsCancellationRequested) { }
        catch (Exception e) { Log($"桥接停止：{e.Message}"); Volatile.Write(ref _snapshot, Snapshot with { Status = $"桥接异常：{e.Message}", LinkUp = false }); }
        finally { lock (_gateLock) { _sim = null; _recorder = null; } }
    }
    public async ValueTask DisposeAsync()
    {
        _stop.Cancel();
        if (_task != null) await _task.ConfigureAwait(false);
        _stop.Dispose();
    }
}
