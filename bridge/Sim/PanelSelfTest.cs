namespace AirYoke.Bridge.Sim;

internal static class PanelSelfTest
{
    public static bool Run()
    {
        static void Check(bool ok, string reason)
        {
            if (!ok) throw new InvalidOperationException(reason);
        }
        long now = 2000;
        var events = new List<(uint Id, int Value)>();
        using var output = new SimConnectOutput((id, data) => events.Add((id, unchecked((int)data))), () => now);
        var frame = new Protocol.State(1, 0x81, 0, 0, 16000, 0, 0, 0, 2000, 91,
            Steering: 32767, Command: 2, CommandId: 1);
        void Tick(Protocol.State state)
        {
            events.Clear();
            output.Apply(state);
            output.TestTick();
        }
        void Data(double angle = 0, double limit = 22.5)
        {
            output.TestPanelValue(6, 1);
            output.TestPanelValue(10, .25);
            output.TestPanelValue(15, limit);
            output.TestPanelValue(16, angle);
            output.TestPanelValue(18, 1);
            output.TestPanelValue(24, .2);
            output.TestPanelValue(25, 1);
            output.TestPanelValue(26, .75);
            output.TestPanelValue(27, 61);
            output.TestPanelValue(28, 62);
            output.TestPanelValue(29, 4);
        }
        Check(frame.Aircraft == 4 && (frame.Flags & Protocol.FlagYokeEnabled) == 0, "机型标志冲突");
        byte[] bytes = new byte[46];
        Protocol.EncodeState(frame, bytes);
        Check(Protocol.TryDecodeState(bytes, out var decoded) && frame == decoded, "专属操纵包回读错误");
        Check(AircraftProfile.Identify(@"D:\MSFS\asobo_fa18e\aircraft.cfg") == 4, "完整路径识别错误");
        Check(AircraftProfile.Identify("Asobo_FA18E_mod") != 4, "不得误认第三方机模");
        Data();
        Tick(frame);
        Check(events.Count == 0 && output.BuildTelemetry(1).EngineFlags == 16, "错机仍输出");
        output.TestAircraft.SetIdentity(@"SimObjects\Airplanes\Asobo_FA18E\aircraft.CFG");
        Data(limit: 0);
        Tick(frame);
        Check(events.Contains((35, 2048)) && !events.Any(x => x.Id is 33 or 34), "等待游戏确认前禁止前轮轴");
        Data();
        Tick(frame);
        Check(!events.Any(x => x.Id == 35) && events.Contains((34, -16383)), "单次点击不能反复切换或遗漏横杆");
        now += 460;
        Data();
        Tick(frame);
        Check(events.Contains((34, 0)) && events.Contains((33, -16384)), "前轮无响应时未释放原通道或切换轴");
        now += 600;
        Data();
        Tick(frame);
        Check(output.BuildTelemetry(2).SteeringStatus == 3, "持续无响应必须提示");
        Data(10);
        Tick(frame);
        var t = output.BuildTelemetry(3);
        Check(t.SteeringStatus == 2 && t.WheelAngle == 10 && t.SteerLimit == 22.5 &&
            t.ThrottlePos == .25f && t.ThrottlePos2 == .75f && t.N1Left == 61 && t.N1Right == 62 &&
            t.Ground == 2 && float.IsNaN(t.Mach), "专属反馈不能伪造或错位");
        bytes = new byte[122];
        Protocol.EncodeTelemetry(t, bytes);
        Check(Protocol.TryDecodeTelemetry(bytes, out var echo) && echo == t, "专属遥测往返错误");
        Tick(frame with { Steering = 0, Rudder = 0, Command = 4, CommandId = 2 });
        Check(events.Contains((33, 0)) && events.Contains((3, 0)) && !events.Any(x => x.Id == 36), "松手释放或地面收起保护错误");
        output.TestPanelValue(25, 0);
        Tick(frame with { Command = 4, CommandId = 3 });
        Check(events.Any(x => x.Id == 36) && !events.Any(x => x.Id is 33 or 34), "空中不能发送转向");
        Tick(frame with { Command = 6, CommandId = 4 });
        Check(events.Any(x => x.Id == 38), "漏发配平操作");
        Tick(frame with { Command = 6, CommandId = 4 });
        Check(!events.Any(x => x.Id == 38), "收到重复配平操作");
        Data();
        Tick(frame with { Steering = -32767, SteeringMode = 1 });
        Check(events.Contains((34, 16383)), "左转量程错误");
        now += 201;
        events.Clear();
        output.TestTick();
        Check(events.Contains((34, 0)), "触控过期未回中");
        now += 300;
        Check(float.IsNaN(output.BuildTelemetry(4).WheelAngle), "过期回读仍显示");
        Console.WriteLine("模拟器专属面板、方向回读、事件切换、超时、去重、起落架和配平自检通过");
        return true;
    }
}
