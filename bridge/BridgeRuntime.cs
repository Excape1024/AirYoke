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
    private readonly InputGate _gate = new();
    private readonly CancellationTokenSource _stop = new();
    private readonly ConcurrentQueue<string> _logs = new();
    private readonly bool _dryRun, _bluetoothEnabled, _wiredEnabled, _startAdb;
    private ISimOutput? _sim;
    internal string TouchReadback => _sim is SimConnectOutput sim ? sim.TouchReadback() : "";
    private Task? _task;
    private long _received;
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
            if (!_gate.Accept(source, state, Environment.TickCount64)) return;
            Interlocked.Increment(ref _received);
            state = _gate.Last;
            if ((state.Flags & Protocol.FlagLinkProbe) == 0) _sim?.Apply(state);
            if (previous.RequestId != state.RequestId || previous.Flags != state.Flags ||
                (state.Flags & Protocol.FlagLinkProbe) != 0) Interlocked.Exchange(ref _forceFeedback, 1);
        }
    }
    private async Task Run()
    {
        using var udp = new UdpServer(s => Receive("USB 网络共享", s), Log);
        using var tcp = new TcpServer(s => Receive("ADB 有线", s), Log);
        using var bt = new BluetoothServer(s => Receive("蓝牙", s), Log);
        using var adb = new AdbReverse(Log, () => tcp.Connected || Snapshot.Channel == "蓝牙");
        using ISimOutput sim = _dryRun ? new DryRunOutput() : new SimConnectOutput(Log);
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
                    telemetry = sim.BuildTelemetry(seq++) with
                    {
                        AckSession = up ? state.Session : 0, AckSeq = state.Seq,
                        EchoTimestampMs = state.TimestampMs, AckRequestId = state.RequestId
                    };
                    // 仅活动通道回传；每条流写入都有超时，蓝牙独立保留最新一帧。
                    if (up && source == "蓝牙") bt.SendTelemetry(telemetry);
                    else if (up && source == "USB 网络共享") udp.SendTelemetry(telemetry);
                    else if (up && source == "ADB 有线") tcp.SendTelemetry(telemetry);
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
        finally { _sim = null; }
    }
    public async ValueTask DisposeAsync()
    {
        _stop.Cancel();
        if (_task != null) await _task.ConfigureAwait(false);
        _stop.Dispose();
    }
}
