using System.Diagnostics;
using AirYoke.Bridge;
using AirYoke.Bridge.Link;
using AirYoke.Bridge.Sim;
using static AirYoke.Bridge.Link.ContinuityGate;

// 两条真实回环字节流。模拟器使用生产输出类的事件接收口，绝不加载 SimConnect DLL。
internal static class ContinuityLoop
{
    private static long Now() => Environment.TickCount64;
    private static void Check(bool value, string why)
    {
        if (!value) throw new InvalidOperationException(why);
    }

    private sealed class F18 : ISimOutput
    {
        private readonly SimConnectOutput _output;
        public string Name => "F/A-18E test";
        public bool IsConnected => true;
        public int Delivered, Targets, Replays, FreshTargets, Trims, Writes, InvalidWrites;
        public long LastTarget, FirstBt, LastAdb, LastWrite;
        public int Session;
        public string Incoming = "";
        public bool Cut, RejectedBySim, UnexpectedRelease, SessionChanged, ExitRelease;
        public volatile bool Writing;

        public F18()
        {
            _output = new SimConnectOutput((id, raw) =>
            {
                if (id == 38) Interlocked.Increment(ref Trims);
                if (id != 4) return;
                int data = unchecked((int)raw);
                // 仅允许两次手动指定的 65% 和 78% 推力，禁止回零或其他预设值。
                if (data is not (>= 4910 and <= 4920 or >= 9170 and <= 9180))
                    Interlocked.Increment(ref InvalidWrites);
                Interlocked.Exchange(ref LastWrite, Now());
                Interlocked.Increment(ref Writes);
            }, Now);
        }

        // 所有 Apply 均在下方 ingress 锁内同步触发。
        public void Apply(in Protocol.State state)
        {
            Delivered++;
            if (state.ThrottleEngaged)
            {
                bool fresh = state.ThrottleNorm > .75f;
                if (Cut)
                {
                    if (fresh) FreshTargets++;
                    else Replays++;
                }
                else
                {
                    if (Targets == 0) Session = state.Session;
                    if (Session != state.Session) SessionChanged = true;
                    Targets++;
                    LastTarget = Now();
                    if (Incoming == Adb) LastAdb = LastTarget;
                    if (Incoming == Bt && FirstBt == 0) FirstBt = LastTarget;
                }
            }
            else if (!Cut && Targets > 0) UnexpectedRelease = true;
            if (FreshTargets > 0 && (state.Flags & Protocol.FlagRelease) != 0) ExitRelease = true;
            _output.Apply(state);
        }

        public Protocol.Telemetry BuildTelemetry(int seq)
        {
            _output.TestAircraft.SetIdentity(@"SimObjects\Airplanes\Asobo_FA18E\aircraft.CFG");
            _output.TestPanelValue(10, .65);
            _output.TestPanelValue(26, .65);
            _output.TestPanelValue(27, 64);
            _output.TestPanelValue(28, 66);
            _output.TestPanelValue(24, .1);
            _output.TestPanelValue(25, 1);
            _output.TestTick();
            var t = _output.BuildTelemetry(seq);
            Writing = (t.SystemFlags & Protocol.SystemThrottleWriting) != 0;
            if (Volatile.Read(ref Targets) > 10 && !Volatile.Read(ref Cut) && !Writing) RejectedBySim = true;
            return t with { SystemFlags = (byte)(t.SystemFlags | 1), Aircraft = 4 };
        }

        public void Dispose() => _output.Dispose();
    }

    private static async Task<int> Main(string[] args)
    {
        var mode = args[0];
        bool dual = mode is "dual-silent" or "dual-reset" or "dual-ack";
        bool v8 = mode == "v8-bt";
        bool ackOnly = mode == "dual-ack";
        bool closeSocket = mode == "dual-reset";
        var sim = new F18();
        var ingress = new object();
        bool blockAdb = false, blockBoth = false;
        int reset = 0, btPackets = 0;
        Protocol.State? late = null;
        BridgeRuntime? test = null;
        void Receive(string source, Protocol.State frame)
        {
            lock (ingress)
            {
                if (source == Bt) btPackets++;
                if (blockBoth || source == Adb && blockAdb && !ackOnly) return;
                // 旧版蓝牙桥接只回显原请求，不协商扩展。
                if (v8 && frame.Proof != null) throw new InvalidOperationException("v9 without negotiation");
                if (source == Adb && frame.ThrottleEngaged) late = frame;
                sim.Incoming = source;
                test!.TestReceive(source, frame);
            }
        }
        using var adb = new TcpServer(s => Receive(Adb, s), Console.WriteLine, 9000)
        {
            TestWrite = async (stream, packet, token) =>
            {
                if (Interlocked.Exchange(ref reset, 0) == 1) throw new IOException("injected ADB socket failure");
                await stream.WriteAsync(packet, token);
            }
        };
        using var bluetooth = new TcpServer(s => Receive(Bt, s), Console.WriteLine, 0);
        await using var runtime = new BridgeRuntime(true, false, false, false)
        {
            TestSim = sim,
            TestFeedback = (source, packet) =>
            {
                if (Volatile.Read(ref blockBoth)) return;
                if (source == Bt) bluetooth.SendTelemetry(v8 && packet.AckRequestId == Support
                    ? packet with { AckRequestId = Offer } : packet);
                if (source == Adb && (!Volatile.Read(ref blockAdb) || Volatile.Read(ref reset) == 1))
                    adb.SendTelemetry(packet);
            }
        };
        test = runtime;
        // 固定端口来自手机生产 TcpLink。监听失败必须直接退出，不能向其他桥接发包。
        Check(adb.Start() && bluetooth.Start(), "loopback unavailable, stop other bridge instances");
        runtime.Start();
        var start = new ProcessStartInfo("java") { UseShellExecute = false };
        foreach (var arg in new[] { $"-Dfixture.btPort={bluetooth.Port}", $"-Dfixture.dir={args[2]}",
            "-cp", args[1], "Flight", mode }) start.ArgumentList.Add(arg);
        using var phone = Process.Start(start) ?? throw new InvalidOperationException("JVM did not start");

        async Task Wait(Func<bool> ready, int limit, string why)
        {
            long deadline = Now() + limit;
            while (true)
            {
                lock (ingress) { if (ready()) return; }
                Check(!phone.HasExited && Now() < deadline, why);
                await Task.Delay(4);
            }
        }

        try
        {
            await Wait(() => sim.Targets >= 30 && sim.Writing, 17_000, "initial F18 throttle not received");
            Check(v8 ? sim.LastAdb == 0 && sim.FirstBt > 0 : sim.LastAdb > 0 && sim.FirstBt == 0,
                "unexpected initial owner");
            long gap = 0;
            if (dual)
            {
                lock (ingress)
                {
                    Check(late?.Proof != null && btPackets > 0, "missing paired transport");
                    if (closeSocket) Interlocked.Exchange(ref reset, 1);
                    Volatile.Write(ref blockAdb, true);
                }
                await Wait(() => sim.FirstBt > 0, 1200, "BT did not take over");
                lock (ingress)
                {
                    gap = sim.FirstBt - sim.LastAdb;
                    Check(gap <= Protocol.ControlLimitMs && !sim.SessionChanged, "interrupted takeover");
                    int delivered = sim.Delivered;
                    sim.Incoming = Adb;
                    runtime.TestReceive(Adb, late!.Value);
                    Check(sim.Delivered == delivered, "late owner replayed");
                }
                await Task.Delay(400);
            }
            else if (!v8) Check(btPackets == 0, "unexpected radio with wired-only preference");

            lock (ingress)
            {
                Check(!sim.UnexpectedRelease && !sim.RejectedBySim && sim.Writing,
                    "unwanted throttle release before blackout");
                Check(sim.Trims == 1, "trim did not execute exactly once");
                Volatile.Write(ref sim.Cut, true);
                Volatile.Write(ref blockBoth, true);
            }
            await Task.Delay(300);
            Check(!sim.Writing, "watchdog did not release after loss of both routes");
            long release = Interlocked.Read(ref sim.LastWrite) - sim.LastTarget;
            Check(release <= Protocol.ControlLimitMs + 2, "expired throttle event");
            int pausedAt = Volatile.Read(ref sim.Writes);
            await Task.Delay(450);
            Check(pausedAt == Volatile.Read(ref sim.Writes), "throttle during blackout");
            lock (ingress)
            {
                Volatile.Write(ref blockAdb, false);
                Volatile.Write(ref blockBoth, false);
            }
            await Wait(() => sim.FreshTargets > 0 && sim.Writing, 10_000, "missing deliberate re-arm");
            await phone.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(3));
            Check(phone.ExitCode == 0 && sim.ExitRelease && !sim.Writing, "phone did not release on stop");
            Check(sim.Trims == 1 && sim.Replays == 0 && sim.InvalidWrites == 0, "duplicate command or stale target");
            Console.WriteLine($"PASS mode={mode} takeoverGapMs={gap} lastWriteMs={release} " +
                $"writes={sim.Writes} trims={sim.Trims} staleTargets={sim.Replays}");
            return 0;
        }
        catch (Exception e)
        {
            Console.Error.WriteLine($"FAIL {mode} {e.Message}, targets={sim.Targets} btPackets={btPackets}");
            foreach (var line in runtime.Logs.TakeLast(15)) Console.Error.WriteLine(line);
            return 1;
        }
        finally
        {
            if (!phone.HasExited) phone.Kill();
        }
    }
}
