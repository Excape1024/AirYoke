using System.Diagnostics;
using AirYoke.Bridge;
using AirYoke.Bridge.Link;
using AirYoke.Bridge.Sim;
using State = AirYoke.Bridge.Protocol.State;
using Telemetry = AirYoke.Bridge.Protocol.Telemetry;

namespace AirYoke;

/// <summary>直接驱动通信仲裁器和 SimConnect 事件出口。无硬件、网络或游戏依赖。</summary>
internal static class ContinuityStress
{
    private const byte Model = 0x80 | Protocol.FlagCalibrated;
    private const byte Manual = Model | Protocol.FlagThrottleEngaged | Protocol.FlagYokeEnabled;

    private static void Check(bool ok, string why)
    {
        if (!ok) throw new InvalidOperationException("Continuity: " + why);
    }

    // 油门、空速、高度、垂直速度和地面标志为合成输入，只验证操纵传输。
    private readonly record struct Profile(short Lever, int Speed, int Feet, int VSpeed, bool Ground);
    private static readonly Profile[] Flight =
    [
        new(4800, 14, 12, 0, true), new(27000, 140, 18, 1000, false),
        new(32767, 360, 2000, 6500, false), new(24500, 480, 26000, 0, false),
        new(26700, 370, 11000, -200, false), new(18800, 300, 250, 0, false),
        new(11500, 208, 1200, -900, false), new(13900, 143, 300, -750, false),
        new(0, 98, 12, 0, true), new(31000, 163, 200, 2600, false)
    ];

    private sealed class Bench : IDisposable
    {
        private readonly ContinuityGate _gate = new();
        private readonly LinkSeal _seal;
        private readonly SimConnectOutput _sim;
        private readonly int[] _echo = new int[4];
        private readonly byte[] _buffer = new byte[Protocol.MaxTelemetrySize];
        private int _up = int.MaxValue - 550, _down, _throttle, _rudder, _axis;
        private int _lastTarget, _lastRudder;
        private readonly int _session;
        public long Now = (long)int.MaxValue - 3000;
        public byte Owner { get; private set; } = 1;
        public int CommandCount { get; private set; }
        public int CommandsIssued { get; private set; }
        public int Writes => _throttle;
        public long LastAt => _gate.LastAt;
        public int Generation => _gate.Generation;
        public byte Reserve => Owner == 1 ? (byte)2 : (byte)1;
        private static string Source(byte id) => id switch
        {
            1 => ContinuityGate.Bt, 2 => ContinuityGate.Adb, 3 => ContinuityGate.Usb,
            _ => throw new ArgumentOutOfRangeException(nameof(id))
        };

        public Bench(int session = 18001)
        {
            _session = session;
            _sim = new SimConnectOutput(OnEvent, () => Now);
            var key = new byte[32];
            new Random(session).NextBytes(key); // 仅作可重复的测试夹具。
            _seal = new LinkSeal(key);
            var probe = Empty(Protocol.FlagLinkProbe) with { RequestId = ContinuityGate.Offer };
            Accept(probe, Owner);
            Check(_gate.Reply(Source(Owner), Raw(), Now).HasValue, "未回应协商");
            Now += 10;
            var join = Empty(Protocol.FlagLinkProbe) with { Proof = new LinkProof(1, 1, 0, 0, key) };
            Accept(join, Owner);
            Reply(join, Owner);
            Now += 10;
            var idle = Signed(Empty(0), Owner, 4);
            Accept(idle, Owner);
            Refresh(Flight[0]);
            _sim.Apply(_gate.Last);
            _sim.TestTick();
            Reply(idle, Owner);
        }

        private void OnEvent(uint id, uint data)
        {
            switch (id)
            {
                case 4: _throttle++; _lastTarget = unchecked((int)data); break;
                case 3: _rudder++; _lastRudder = unchecked((int)data); break;
                case 1: _axis++; break;
                case 36 or 37 or 38 or 39: CommandCount++; break;
                case 5 or 6 or 7 or 30 or 31: throw new InvalidOperationException("F/A-18E 收到了异常推力指令");
            }
        }

        private void Refresh(Profile profile)
        {
            _sim.TestAircraft.SetIdentity(@"SimObjects\Airplanes\Asobo_FA18E\aircraft.CFG");
            _sim.TestPanelValue(0, profile.Speed);
            _sim.TestPanelValue(1, profile.Feet);
            _sim.TestPanelValue(5, profile.VSpeed);
            _sim.TestPanelValue(25, profile.Ground ? 1 : 0);
            _sim.TestPanelValue(6, 0);
            _sim.TestPanelValue(24, .1);
            _sim.TestPanelValue(10, profile.Lever / Protocol.AxisMax);
            _sim.TestPanelValue(26, profile.Lever / Protocol.AxisMax);
            _sim.TestPanelValue(27, 65);
            _sim.TestPanelValue(28, 66);
        }

        private State Empty(byte flags) => new(unchecked(++_up), (byte)(Model | flags), 0, 0, 0, 0,
            0, 0, unchecked((int)Now), _session);
        private State Signed(State frame, byte path, byte kind) =>
            _seal.Sign(frame, kind, path, Generation + (kind == 3 ? 1 : 0), _echo[path]);

        public State Packet(int index, int delay = 0, int age = 0, byte next = 0, int command = 0)
        {
            var point = Flight[index % Flight.Length];
            var frame = Empty(Manual) with
            {
                TimestampMs = unchecked((int)(Now - delay)), ControlAgeMs = checked((ushort)age),
                Elevator = 1300, Aileron = (short)(index % 2 == 0 ? -2200 : 7000),
                Throttle = point.Lever, Rudder = (short)(index % 2 == 0 ? 10000 : -9000),
                CommandId = command, Command = command == 0 ? (byte)0 : command % 2 == 1 ? (byte)6 : (byte)5
            };
            return next == 0 ? Signed(frame, Owner, 4) : Signed(frame, next, 3);
        }

        private void Accept(State packet, byte path)
        {
            if (!_gate.Accept(Source(path), packet, Now))
                throw new InvalidOperationException($"未接收有效帧 t={Now} path={path} seq={packet.Seq} gen={Generation}");
            Check(_gate.Source == Source(path) && _gate.Last.Seq == packet.Seq && LastAt == Now, "接收状态不一致");
        }

        public void Reject(State packet, byte path)
        {
            var before = (_gate.Last, LastAt, _gate.Source, Generation);
            Check(!_gate.Accept(Source(path), packet, Now) &&
                before == (_gate.Last, LastAt, _gate.Source, Generation), "被拒的包影响了操纵权或时效");
        }

        public void Beat(byte path)
        {
            var beat = Signed(Empty(Protocol.FlagLinkProbe), path, 2);
            Reject(beat, path);
            Reply(beat, path);
        }

        private Telemetry Raw()
        {
            var sample = _sim.BuildTelemetry(++_down);
            return sample with { SystemFlags = (byte)(sample.SystemFlags | 1) };
        }

        private void Reply(State sent, byte path, bool wire = false)
        {
            Telemetry reply = _gate.Reply(Source(path), Raw(), Now) ??
                throw new InvalidOperationException($"缺少回包 path={path} seq={sent.Seq}");
            if (wire)
            {
                int size = Protocol.EncodeTelemetry(reply, _buffer);
                Check(Protocol.TryDecodeTelemetry(_buffer.AsSpan(0, size), out reply), "回包解析失败");
            }
            Check(_seal.Verify(reply) && reply.AckSession == _session && reply.AckSeq == sent.Seq &&
                reply.EchoTimestampMs == sent.TimestampMs, "签名或确认不匹配");
            _echo[path] = reply.Seq;
        }

        public State Send(int index, int delay = 0, byte next = 0, int command = 0,
            bool wire = false, bool feedback = true)
        {
            var packet = Packet(index, delay: delay, next: next, command: command);
            if (wire)
            {
                int size = Protocol.EncodeState(packet, _buffer);
                Check(Protocol.TryDecodeState(_buffer.AsSpan(0, size), out packet), "上行解析失败");
            }
            var path = next == 0 ? Owner : next;
            int generation = Generation;
            Accept(packet, path);
            Owner = path;
            Check(Generation == generation + (next == 0 ? 0 : 1), "代次未正确切换");
            Refresh(Flight[index % Flight.Length]);
            int writes = _throttle, rudder = _rudder, axis = _axis;
            _sim.Apply(_gate.Last);
            _sim.TestTick();
            Check(_throttle == writes + 1 && _lastTarget == (int)(packet.ThrottleNorm * 32766f - 16383f),
                "推力输出错位或意外交还");
            Check(_rudder == rudder + 1 && _lastRudder == (int)(-packet.RudderNorm * 16383f), "方向舵输出错位");
            Check(_axis == axis + 1, "姿态轴漏发");
            if (command > CommandsIssued) CommandsIssued++;
            Check(CommandCount == CommandsIssued, "离散指令重放或丢失");
            if (feedback) Reply(packet, path, wire);
            return packet;
        }

        public void NoInput()
        {
            int before = Writes;
            _sim.TestTick();
            Check(Writes == before && (_sim.BuildTelemetry(++_down).SystemFlags & Protocol.SystemThrottleRearm) != 0,
                "双路中断后未停止推力写入");
        }

        public void Dispose() => _sim.Dispose();
    }

    private static void RoundTrips()
    {
        using var b = new Bench();
        var clock = Stopwatch.StartNew();
        const int count = 100_000;
        for (int i = 0; i < count; i++)
        {
            b.Now += 10;
            // 一万次配平或起落架指令，各发送两份，序号不同但操作编号相同。
            b.Send(i, command: i % 10 < 2 ? i / 10 + 1 : 0, wire: true);
        }
        Check(b.Writes == count && b.CommandCount == 10_000, "总事件数不符");
        Console.WriteLine($"F/A-18E 10 组合成输入，双向编解码及油门、方向舵各 {b.Writes:N0} 次，" +
            $"重复指令各执行一次共 {b.CommandCount:N0} 次。CPU 所在主机实耗 {clock.Elapsed.TotalSeconds:F2} s");
    }

    private static void Faults()
    {
        using var b = new Bench();
        var rng = new Random(0xFA18);
        long emitted = b.Now;
        for (int i = 0; i < 10_000; i++)
        {
            int jitter = rng.Next(0, 45);
            emitted += 50;
            b.Now = emitted + jitter;
            b.Send(i, delay: jitter);
        }
        for (int i = 0; i < 2_000; i++)
        {
            b.Now += 10;
            var burst = b.Packet(i);
            b.Now += rng.Next(151, 180);
            b.Reject(burst, b.Owner);
            b.Send(i);
            b.Now += 130;
            b.Reject(b.Packet(i, delay: 120, age: 81), b.Owner);
            b.Send(i);
        }
        for (int i = 0; i < 5_000; i++)
        {
            b.Now += 10;
            var late = b.Packet(i);
            b.Now += 10;
            var current = b.Send(i + 1);
            b.Reject(late, b.Owner);
            b.Reject(current, b.Owner);
        }
        Console.WriteLine("已注入随机延迟 10,000 次、突发延迟 2,000 次、输入年龄叠加积压 2,000 次、乱序和重复各 5,000 次");
    }

    private static void Handoffs()
    {
        using var b = new Bench();
        var rng = new Random(123);
        for (int i = 0; i < 1_000; i++)
        {
            byte old = b.Owner;
            byte next = old == 1 && i % 4 == 2 ? (byte)3 : b.Reserve;
            // 备用通道连续确认。
            for (int j = 0; j < 4; j++)
            {
                b.Now += 20;
                b.Send(i);
                b.Beat(next);
            }
            b.Now += 10;
            b.Send(i, command: i + 1);
            // 模拟旧通道断流。延迟到达的旧帧不得越过切换边界。
            b.Now += 5;
            var lost = b.Packet(i);
            b.Now += rng.Next(20, 101);
            b.Send(i, next: next, command: i + 1, wire: true);
            b.Reject(lost, old);
            b.Reject(b.Packet(i), old);
            Check(b.Owner == next && b.Generation == i + 1 && b.CommandCount == i + 1, "接替后控制或事件重复");
        }
        Console.WriteLine($"已注入单路断流和接替 {b.Generation:N0} 次，含 ADB / UDP 与蓝牙双向切换");
        for (int i = 0; i < 500; i++)
        {
            using var lost = new Bench(19000 + i);
            for (int j = 0; j < 4; j++)
            {
                lost.Now += 20;
                lost.Send(i);
                lost.Beat(lost.Reserve);
            }
            long last = lost.LastAt;
            var old = lost.Packet(i);
            lost.Now += 201;
            lost.NoInput();
            lost.Reject(lost.Packet(i, next: lost.Reserve), lost.Reserve);
            lost.Now = last + 501;
            lost.Reject(old, lost.Owner);
            lost.NoInput();
        }
        Console.WriteLine("双路同时中断 500 次，过期锁定，旧输入与迟到的接替均被拒绝");
    }

    internal static void Run()
    {
        RoundTrips();
        Faults();
        Handoffs();
    }

    /// <summary>虚拟时间按 10 ms 推进。实时时钟模式按实际经过时间推进，错过的帧不补发。</summary>
    internal static void Soak(int minutes, bool realTime = false)
    {
        if (minutes is not (30 or 120 or 480)) throw new ArgumentOutOfRangeException(nameof(minutes));
        using var b = new Bench();
        long duration = minutes * 60_000L, start = b.Now;
        long baseline = GC.GetTotalMemory(true), allocated = GC.GetTotalAllocatedBytes();
        long tick = 0, nextBeat = 80;
        int heartbeats = 0;
        var clock = Stopwatch.StartNew();
        Console.WriteLine($"开始 {(realTime ? "实时时钟" : "模拟时钟")} {minutes} 分钟，使用本地签名帧和模拟事件出口");
        while (tick < duration)
        {
            tick += 10;
            if (realTime)
            {
                long wait = tick - clock.ElapsedMilliseconds;
                if (wait > 0) Thread.Sleep((int)wait);
                tick = clock.ElapsedMilliseconds;
            }
            b.Now = start + tick;
            b.Send(b.Writes, wire: b.Writes % 100 == 0, feedback: b.Writes % 2 == 0);
            if (tick >= nextBeat)
            {
                nextBeat = tick + 80;
                b.Beat(b.Reserve);
                heartbeats++;
            }
        }
        clock.Stop();
        long total = GC.GetTotalAllocatedBytes() - allocated;
        long retained = GC.GetTotalMemory(true) - baseline;
        if (!realTime) Check(b.Writes == minutes * 6000, "长时检查丢失操纵");
        Console.WriteLine($"完成 {b.Writes:N0} 帧、{heartbeats:N0} 次备用探测，实耗 {clock.Elapsed.TotalSeconds:F2} s，" +
            $"托管分配 {total / b.Writes} B/帧，GC 后托管内存变化 {retained:N0} B");
    }
}
