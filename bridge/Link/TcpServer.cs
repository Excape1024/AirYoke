using System.Net;
using System.Net.Sockets;
using System.Threading.Channels;

namespace AirYoke.Bridge.Link;

/// <summary>只监听回环。USB 调试与无线调试均由 adb reverse 转发到这里。</summary>
public sealed class TcpServer : IDisposable
{
    private const int ReadTimeoutMs = 3000, WriteTimeoutMs = 200;
    private readonly Action<Protocol.State> _onState;
    private readonly Action<string> _log;
    private readonly TcpListener _listener;
    private readonly CancellationTokenSource _stop = new();
    private readonly object _gate = new();
    private Connection? _active, _candidate;
    private long _lastReceiveTicks;
    private int _disposed;

    private sealed class Connection(TcpClient client)
    {
        internal readonly NetworkStream Stream = client.GetStream();
        internal readonly Channel<Protocol.Telemetry> Feedback = Channel.CreateBounded<Protocol.Telemetry>(
            new BoundedChannelOptions(1) { SingleReader = true, FullMode = BoundedChannelFullMode.DropOldest });
        internal volatile int Session;
        internal long LastInputMs;

        internal void Close()
        {
            Feedback.Writer.TryComplete();
            client.Dispose();
        }
    }

    public DateTime LastReceiveUtc => new(Interlocked.Read(ref _lastReceiveTicks), DateTimeKind.Utc);
    public bool Connected => Volatile.Read(ref _active) != null;
    public string RemoteDescription => Connected ? "127.0.0.1（adb reverse）" : "（未连接）";

    public TcpServer(Action<Protocol.State> onState, Action<string> log)
        : this(onState, log, Protocol.Port) { }

    // 回环检查使用系统分配的端口，无需占用正式端口。
    internal int Port => ((IPEndPoint)_listener.LocalEndpoint).Port;
    internal TcpServer(Action<Protocol.State> onState, Action<string> log, int port)
    {
        _onState = onState;
        _log = log;
        _listener = new TcpListener(IPAddress.Loopback, port);
    }

    /// <summary>开始监听。失败返回 false（通常是端口被占用）。</summary>
    public bool Start()
    {
        try
        {
            _listener.Start();
            _ = AcceptLoop(_stop.Token);
            return true;
        }
        catch (SocketException e)
        {
            string reason = e.SocketErrorCode == SocketError.AddressAlreadyInUse
                ? "端口已被占用，多半是已经有一个桥接程序在运行了"
                : e.Message;
            _log($"TCP 端口 {Port} 无法监听：{reason}");
            return false;
        }
    }

    private async Task AcceptLoop(CancellationToken token)
    {
        while (!token.IsCancellationRequested)
        {
            TcpClient? client = null;
            try
            {
                client = await _listener.AcceptTcpClientAsync(token).ConfigureAwait(false);
                client.NoDelay = true;
                var own = new Connection(client);
                Connection? previous;
                lock (_gate)
                {
                    if (token.IsCancellationRequested) return;
                    previous = _candidate;
                    _candidate = own;
                    client = null; // 由连接负责关闭。
                }
                previous?.Close();
                _ = SendLoop(own);
                _ = ReceiveLoop(own);
            }
            catch (Exception e)
            {
                if (token.IsCancellationRequested) return;
                _log($"ADB TCP 接受连接异常：{e.Message}");
            }
            finally { client?.Dispose(); }
        }
    }

    private bool Receive(Connection own, Protocol.State state)
    {
        bool probe = (state.Flags & Protocol.FlagLinkProbe) != 0;
        if (state.Session == 0 || probe && ((state.Flags &
            (Protocol.FlagRelease | Protocol.FlagThrottleEngaged | Protocol.FlagYokeEnabled)) != 0 ||
            state.Buttons != 0 || state.Command != 0 || state.Throttle != 0 || state.Steering != 0 ||
            state.Rudder != 0 || state.Aux != 0)) return false;
        // 旧发送端在关闭姿态输出的探测帧里可能仍附带上次姿态，绝不将其作为操纵。
        if (probe && state.Proof == null) state = state with { Elevator = 0, Aileron = 0 };
        if (probe && (state.Elevator != 0 || state.Aileron != 0)) return false;
        bool promoted = false;
        Connection? previous = null;
        try
        {
            lock (_gate)
            {
                long now = Environment.TickCount64;
                if (own == _candidate)
                {
                    // 端口探测、坏字节、旧操纵帧不能抢占。活跃期与 InputGate 保持一致。
                    if (!probe || _active != null && (now - _active.LastInputMs <= Protocol.SessionLimitMs ||
                        state.Session == _active.Session && state.Proof == null)) return false;
                    previous = _active;
                    _candidate = null;
                    promoted = true;
                    Volatile.Write(ref _active, own);
                }
                else if (own != _active) return false;

                // 原 TCP 允许多次握手，换会话必须先探测。最终仲裁和过期检查仍由 InputGate 负责。
                if (probe) own.Session = state.Session;
                if (own.Session != state.Session) return false;
                own.LastInputMs = now;
                Interlocked.Exchange(ref _lastReceiveTicks, DateTime.UtcNow.Ticks);
                // 归属检查与交付串行，旧连接迟到的回调不能越过新连接的首包。
                _onState(state);
            }
        }
        finally { previous?.Close(); }
        if (promoted) _log("ADB TCP 已收到手机探测帧，等待会话确认。");
        return true;
    }

    private async Task ReceiveLoop(Connection own)
    {
        var buffer = new byte[4096];
        var decoder = new StateStreamDecoder();
        using var timeout = new CancellationTokenSource(ReadTimeoutMs);
        Action<Protocol.State> onFrame = state =>
        {
            if (Receive(own, state)) timeout.CancelAfter(ReadTimeoutMs);
        };
        string reason = "对端已关闭";
        try
        {
            while (true)
            {
                timeout.Token.ThrowIfCancellationRequested();
                int read = await own.Stream.ReadAsync(buffer, timeout.Token).ConfigureAwait(false);
                if (read == 0) break;
                decoder.Feed(buffer.AsSpan(0, read), onFrame);
            }
        }
        catch (OperationCanceledException) { reason = $"超过 {ReadTimeoutMs} ms 未收到有效帧"; }
        catch (Exception e) { reason = $"接收失败：{e.Message}"; }
        finally { Disconnect(own, reason); }
    }

    public void SendTelemetry(in Protocol.Telemetry telemetry)
    {
        var own = Volatile.Read(ref _active);
        if (own != null && (telemetry.AckSession == 0 || telemetry.AckSession == own.Session))
            own.Feedback.Writer.TryWrite(telemetry);
    }

#if AIRYOKE_CHECKS
    internal Func<NetworkStream, ReadOnlyMemory<byte>, CancellationToken, ValueTask>? TestWrite { get; init; }
#endif

    private async Task SendLoop(Connection own)
    {
        var packet = new byte[Protocol.MaxTelemetrySize];
        using var timeout = new CancellationTokenSource();
        try
        {
            await foreach (var value in own.Feedback.Reader.ReadAllAsync().ConfigureAwait(false))
            {
                if (value.AckSession != 0 && value.AckSession != own.Session) continue;
                int length = Protocol.EncodeTelemetry(value, packet);
                var frame = packet.AsMemory(0, length);
                timeout.CancelAfter(WriteTimeoutMs);
#if AIRYOKE_CHECKS
                if (TestWrite != null) await TestWrite(own.Stream, frame, timeout.Token).ConfigureAwait(false);
                else
#endif
                    await own.Stream.WriteAsync(frame, timeout.Token).ConfigureAwait(false);
                timeout.CancelAfter(Timeout.Infinite);
            }
        }
        catch (OperationCanceledException) { Disconnect(own, $"遥测写入超过 {WriteTimeoutMs} ms"); }
        catch (Exception e) { Disconnect(own, $"遥测写入失败：{e.Message}"); }
    }

    private void Disconnect(Connection own, string reason)
    {
        bool active;
        lock (_gate)
        {
            active = own == _active;
            if (active) Volatile.Write(ref _active, null);
            else if (own == _candidate) _candidate = null;
            else return; // 已由另一条连接或 Dispose 接手清理。
        }
        own.Close();
        _log($"ADB TCP {(active ? "已断开" : "握手未完成")}：{reason}");
    }

    public void Dispose()
    {
        if (Interlocked.Exchange(ref _disposed, 1) != 0) return;
        _stop.Cancel();
        _listener.Stop();
        Connection? active, candidate;
        lock (_gate)
        {
            active = _active;
            candidate = _candidate;
            Volatile.Write(ref _active, null);
            _candidate = null;
        }
        active?.Close();
        candidate?.Close();
        _stop.Dispose();
    }
}
