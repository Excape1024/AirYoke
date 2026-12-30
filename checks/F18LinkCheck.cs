using AirYoke.Bridge;
using AirYoke.Bridge.Link;
using AirYoke.Bridge.Sim;

namespace AirYoke;

/// <summary>使用模拟时钟、真实输入门控与 SimConnect 事件出口，不连接游戏。</summary>
internal static class F18LinkCheck
{
    private static void Check(bool ok, string why)
    {
        if (!ok) throw new InvalidOperationException("F/A-18E " + why);
    }

    public static void Run()
    {
        long now = 1000;
        var events = new List<(uint Id, int Data)>();
        using var sim = new SimConnectOutput((id, data) => events.Add((id, unchecked((int)data))), () => now);
        sim.TestAircraft.SetIdentity(@"SimObjects\Airplanes\Asobo_FA18E\aircraft.CFG");
        var idle = new Protocol.State(1, 0x80, 0, 0, 0, 0, 0, 0, 1000, 91);
        var active = idle with { Flags = 0x80 | Protocol.FlagThrottleEngaged, Throttle = 21000 };
        void Levers() { sim.TestPanelValue(10, .62); sim.TestPanelValue(26, .60); }
        void N1() { sim.TestPanelValue(27, 62); sim.TestPanelValue(28, 66); }
        void Tick(Protocol.State? state = null)
        {
            events.Clear();
            if (state.HasValue) sim.Apply(state.Value);
            sim.TestTick();
        }
        void CheckWriting()
        {
            Check(events.Count(e => e.Id == 4) == 1 && events.Any(e => e.Id == 4 && e.Data > 0) &&
                (sim.BuildTelemetry(0).SystemFlags & Protocol.SystemThrottleWriting) != 0, "手动推力未正确输出");
        }
        void CheckReleased()
        {
            Check(!events.Any(e => e.Id is 4 or 5 or 6 or 30 or 31), "保护期间仍发送了推力指令");
            var status = sim.BuildTelemetry(0).SystemFlags;
            Check((status & (Protocol.SystemThrottleWriting | Protocol.SystemThrottleRearm)) ==
                Protocol.SystemThrottleRearm, "释放后未锁定重新接管");
        }

        Levers(); N1(); Tick(idle);
        Check(sim.BuildTelemetry(0).EngineFlags == 7, "双杆与转速有效位错误");
        for (int i = 0; i < 49; i++) { now += 10; Levers(); Tick(active); CheckWriting(); }
        var packet = sim.BuildTelemetry(1);
        Check(packet.EngineFlags == 5 && packet.EngineAgeMs == 0 && packet.N1Left == 0 &&
            packet.N1Right == 0 && packet.ThrottlePos == .62f && packet.ThrottlePos2 == .60f,
            "迟到的 N1 干扰了双杆有效期，或被伪装成新数据");
        N1();
        now += 200;
        Tick(); CheckWriting();
        now++;
        Tick(); CheckReleased();
        Tick(active); CheckReleased();
        Tick(idle); Tick(active); CheckWriting();

        // 仅右杆过期，不得借用新左杆或 N1 的时间戳。
        Levers();
        for (int i = 0; i < 5; i++)
        {
            now += 100; sim.TestPanelValue(10, .61); N1(); Tick(active);
            if (i < 4) CheckWriting();
        }
        CheckReleased();
        Check(sim.BuildTelemetry(2).EngineFlags == 2, "单侧过期仍允许控制");
        Levers(); Tick(active); CheckReleased();
        Tick(idle); Tick(active); CheckWriting();

        // 保护帧与新快照在同一输出周期到达，仍须先交还。
        sim.Apply(idle with { Flags = 0x80 | Protocol.FlagRelease });
        Tick(active); CheckReleased();
        Tick(idle); Tick(active); CheckWriting();
        Tick(active with { Session = 92 }); CheckReleased();
        Tick(idle with { Session = 92 }); Tick(active with { Session = 92 }); CheckWriting();

        var gate = new InputGate();
        bool Accept(Protocol.State state, int seq, int age) => gate.Accept("ADB", state with
            { Seq = seq, Session = 92, TimestampMs = (int)now - age }, now);
        Check(Accept(idle with { Flags = 0x80 | Protocol.FlagLinkProbe }, 1, 0), "初始探测被拒绝");
        now += 160;
        Check(!Accept(active, 2, 151), "积压过多仍接收");
        Check(!Accept(active with { ControlAgeMs = 81 }, 3, 120), "忽略了手机端控制年龄");
        Check(Accept(active with { ControlAgeMs = 30 }, 4, 120), "有效控制被拒绝");
        Check(gate.Last.ControlAgeMs == 150, "传输积压未计入有效期");
        Tick(gate.Last); CheckWriting();
        now += 51; Tick(); CheckReleased();
        now += 500;
        Check(!Accept(active, 5, 0), "超时后旧会话可重放");
        Check(gate.Accept("ADB", idle with { Session = 93, TimestampMs = (int)now,
            Flags = 0x80 | Protocol.FlagLinkProbe }, now), "新会话无法接管");
        Levers(); N1(); Tick(active with { Session = 93 }); CheckReleased();
        // 即使杆位、N1 都恢复，旧机模身份过期也必须拒绝接管。
        Check(sim.BuildTelemetry(3).EngineFlags == 16, "未拒绝过期机模身份");
        sim.TestAircraft.SetIdentity(@"SimObjects\Airplanes\Asobo_FA18E\aircraft.CFG");
        Tick(active with { Session = 93 }); CheckReleased();
        Tick(idle with { Session = 93 }); Tick(active with { Session = 93 }); CheckWriting();
        sim.TestPanelValue(26, double.NaN);
        Tick(active with { Session = 93 }); CheckReleased();
        Check(sim.BuildTelemetry(4).EngineFlags == 2, "非有限杆位仍被当成有效反馈");

        Console.WriteLine("F/A-18E 检查通过：双杆、N1、积压、断流、跨会话保护与手动重新接管");
    }
}
