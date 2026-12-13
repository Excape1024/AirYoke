namespace AirYoke.Bridge.Sim;

/// <summary>使用实际桥接输出和内存遥测，验证机模隔离、控制事件及协议字节。</summary>
internal static class AircraftSelfTest
{
    internal static bool Run()
    {
        void Check(bool ok, string message) { if (!ok) throw new InvalidOperationException(message); }
        try
        {
            CheckFbwHandles(Check);
            Check(AircraftProfile.Identify(@"SimObjects\Airplanes\microsoft-aircraft-a320neo\aircraft.cfg") == 1, "V2 身份识别失败");
            Check(AircraftProfile.Identify(@"SimObjects\Airplanes\FlyByWire_A320_NEO\aircraft.cfg") == 2, "FBW 身份识别失败");
            Check(AircraftProfile.Identify("FlyByWire A380") == 255, "不能把 A380 当成 A320");
            double[] calibration = [-1, -.95, -.8, -.7, -.55, -.45, .05, .15, .45, .55, .95, 1];
            Check(AircraftProfile.TryMapAxis(25f / 45, calibration, true, out int cl) && cl == 1638, "CL 应映射实际校准中心");
            Check(AircraftProfile.TryMapAxis(35f / 45, calibration, true, out int flex) && flex == 8192, "FLX 校准映射错误");
            Check(!AircraftProfile.TryMapAxis(0, new double[12], true, out _), "未初始化的零校准不能使用");
            Check(!AircraftProfile.TryMapAxis(-1, calibration, false, out _), "关闭轴反推时不得发送负轴目标");
            var invalid = (double[])calibration.Clone(); invalid[7] = double.NaN;
            Check(!AircraftProfile.TryMapAxis(0, invalid, true, out _), "非有限校准必须拒绝");
            invalid = (double[])calibration.Clone(); invalid[6] = -.9;
            Check(!AircraftProfile.TryMapAxis(0, invalid, true, out _), "交叉卡位必须拒绝");
            foreach (byte model in new byte[] { 1, 2 })
            {
                long now = 1000;
                var events = new List<(uint Id, uint Data)>();
                using var output = new SimConnectOutput((id, data) => events.Add((id, data)), () => now);
                var source = output.TestAircraft;
                string path = model == 1 ? "microsoft-aircraft-a320neo" : "FlyByWire_A320_NEO";
                source.SetIdentity(path);
                void Feed(float angle = 25, float n1 = 60)
                {
                    source.SetIdentity(path);
                    for (int i = 0; i < AircraftTelemetry.FieldCount; i++) source.Record(model, i, 0);
                    source.Record(model, 0, angle); source.Record(model, 1, angle);
                    source.Record(model, 2, n1); source.Record(model, 3, n1 + 1);
                    source.Record(model, 4, 1); source.Record(model, 5, 1);
                    for (int i = 0; i < 12; i++)
                    {
                        source.Record(model, 6 + i, calibration[i]);
                        source.Record(model, 18 + i, calibration[i]);
                    }
                    source.Record(model, 30, 2);
                    if (model == AircraftProfile.FlyByWire) source.Record(model, AircraftTelemetry.FbwReady, 1);
                }
                Feed();
                var state = new Protocol.State(1, (byte)(model << 3), 0, 0, 0, (short)(32767 * 25 / 45), 0, 0, 0);
                output.Apply(state); output.TestTick(); events.Clear();
                state = state with { Flags = (byte)(state.Flags | 4) };
                output.Apply(state); output.TestTick();
                Check(events.Contains((30u, 1638u)) && events.Contains((31u, 1638u)), "必须给双发动机发送校准后的轴值");
                Check(!events.Any(e => e.Id is 4 or 5 or 6 or 7), "专用机模不能混发原版油门和反推事件");
                source.Record(model, 24, .2); source.Record(model, 25, .3);
                events.Clear(); output.Apply(state); output.TestTick();
                Check(events.Contains((30u, 1638u)) && events.Contains((31u, 4096u)), "双轴校准不同必须分别映射");
                Feed();
                var first = output.BuildTelemetry(42);
                now += 100; Feed(25, 83);
                var next = output.BuildTelemetry(43);
                Check(first.ThrottlePos == next.ThrottlePos && next.ThrottlePos2 == next.ThrottlePos && next.N1Left == 83,
                    "自动推力改变 N1 时不得移动手机杆位");
                source.Record(model, 1, 35);
                Check(output.BuildTelemetry(44).ThrottlePos2 != next.ThrottlePos, "两杆不一致时不得合并或平均");
                var bytes = new byte[Protocol.TelemetrySize]; Protocol.EncodeTelemetry(next, bytes);
                int expectedFlags = model == AircraftProfile.FlyByWire ? 15 | Protocol.FbwParkingValid : 15;
                Check(bytes.Length == 122 && bytes[2] == 8 && bytes[45] == model && bytes[46] == expectedFlags && bytes[77] == 5, "协议八扩展布局错误");
                Check(Protocol.TryDecodeTelemetry(bytes, out var decoded) && decoded == next, "扩展遥测往返失败");
                bytes[2] = 4;
                Check(!Protocol.TryDecodeTelemetry(bytes, out _), "必须拒绝旧协议遥测");
                Feed(-20);
                events.Clear(); output.Apply(state with { Throttle = -32767 }); output.TestTick();
                Check(events.Any(e => e.Id == 30 && unchecked((int)e.Data) < 0), "反推应走每根校准轴");
                events.Clear(); now += 501; output.TestTick();
                Check(events.Contains((30u, unchecked((uint)-8192))) && events.Contains((31u, unchecked((uint)-8192))), "断线应释放双轴反推到缓存慢车");
                Check((source.Read(model).Flags & 3) == 0, "过期杆位和 N1 必须失效");
                Feed(); events.Clear(); output.Apply(state); output.TestTick();
                Check(!events.Any(e => e.Id is 30 or 31), "反馈恢复不能自行重放旧接管");
                output.Apply(state with { Flags = (byte)(model << 3) }); output.TestTick();
                events.Clear(); output.Apply(state); output.TestTick();
                Check(events.Any(e => e.Id == 30), "交还后重新接管应恢复控制");
                source.SetIdentity("Cessna 172");
                events.Clear(); output.Apply(state); output.TestTick();
                Check(!events.Any(e => e.Id is 30 or 31) && (source.Read(model).Flags & 16) != 0, "错误机模必须停止油门并提示不匹配");
                source.SetIdentity(path);
                Check((source.Read(model).Flags & 3) == 0, "切回机模不能复用上一次的旧反馈");
                Feed(); source.Record(model, 0, double.NaN);
                Check((source.Read(model).Flags & 1) == 0, "非法杆位必须立即失效");
                Feed(); source.Record(model, 2, double.NaN);
                var partial = source.Read(model);
                Check((partial.Flags & 1) != 0 && (partial.Flags & 2) == 0 && partial.Age < 500,
                    "N1 失效不能污染有效杆位年龄");
            }
            // 通用模式没有机模专用回读，仍可明确接管；交还不能发送空客 CL。
            long genericNow = 1000;
            var genericEvents = new List<(uint Id, uint Data)>();
            using (var genericOutput = new SimConnectOutput((id, data) => genericEvents.Add((id, data)), () => genericNow))
            {
                var idle = new Protocol.State(1, 3 << 3, 0, 0, 0, 0, 0, 0, 0, 123);
                genericOutput.Apply(idle); genericOutput.TestTick(); genericEvents.Clear();
                var manual = idle with { Seq = 2, Flags = (3 << 3) | Protocol.FlagThrottleEngaged, Throttle = 32767 };
                genericOutput.Apply(manual); genericOutput.TestTick();
                Check(genericEvents.Contains((4u, 16383u)), "通用模式必须在无专用反馈时输出标准油门");
                Check(!genericEvents.Any(e => e.Id is 30 or 31), "通用模式不能发送专用校准轴");
                var genericTelemetry = genericOutput.BuildTelemetry(1);
                Check(genericTelemetry.Aircraft == 3 && genericTelemetry.EngineFlags == 0, "通用模式不能伪造杆位或错误报机模不匹配");
                genericEvents.Clear(); genericOutput.Apply(idle); genericOutput.TestTick();
                Check(!genericEvents.Any(e => e.Id is 4 or 30 or 31), "通用交还不能发 CL 或零油门");
                genericOutput.TestFlapsCount(3);
                genericNow += 100; genericEvents.Clear();
                genericOutput.Apply(idle with { Buttons = 0x4000, Aux = 1 << 10 }); genericOutput.TestTick();
                Check(genericEvents.Contains((32u, 8192u)), "三档襟翼中间位置映射错误");
                genericOutput.TestFlapsCount(9);
                genericNow += 100; genericEvents.Clear();
                genericOutput.Apply(idle with { Buttons = 0x4000, Aux = 7 << 10 }); genericOutput.TestTick();
                Check(genericEvents.Contains((32u, 14335u)), "九档襟翼不能截断为五档");
                var bytes = new byte[Protocol.TelemetrySize];
                var actual = genericOutput.BuildTelemetry(2);
                Protocol.EncodeTelemetry(actual, bytes);
                Check(bytes[77] == 9 && Protocol.TryDecodeTelemetry(bytes, out var back) && back == actual, "襟翼档位回传失败");
                genericNow += 1501; genericEvents.Clear();
                genericOutput.Apply(idle with { Buttons = 0x4000, Aux = 7 << 10 }); genericOutput.TestTick();
                Check(!genericEvents.Any(e => e.Id == 32) && genericOutput.BuildTelemetry(3).FlapsCount == 0, "襟翼档位过期后不能沿用");
                genericOutput.Apply(manual with { Throttle = -32767 }); genericOutput.TestTick(); genericEvents.Clear();
                genericNow += 501; genericOutput.TestTick();
                Check(genericEvents.Contains((7u, 0u)) && genericEvents.Contains((4u, unchecked((uint)-16383))), "通用断线必须释放反推");
                Check(!genericEvents.Any(e => e.Id == 6), "通用反推退出不能沿用原版空客的油门增量补偿");
                genericEvents.Clear(); genericOutput.Apply(manual); genericOutput.TestTick();
                Check(!genericEvents.Any(e => e.Id == 4), "断线后不能自行恢复通用油门");
                genericOutput.Apply(idle); genericOutput.TestTick(); genericEvents.Clear();
                genericOutput.Apply(manual); genericOutput.TestTick();
                Check(genericEvents.Contains((4u, 16383u)), "重新交还并接管后应恢复通用油门");
                genericOutput.ResetForAircraftLoad(); genericEvents.Clear();
                genericOutput.Apply(manual); genericOutput.TestTick();
                Check(genericEvents.Count == 0 && genericOutput.BuildTelemetry(4).FlapsCount == 0, "切机后应暂停控制并清除旧襟翼信息");
                genericNow += 501; genericOutput.Apply(manual); genericOutput.TestTick();
                Check(!genericEvents.Any(e => e.Id == 4), "切机后不能恢复上一架飞机的油门");
            }
            Console.WriteLine("专用与通用机模、油门交还、动态襟翼、断线释放及协议八自检通过");
            return true;
        }
        catch (InvalidOperationException ex) { Console.Error.WriteLine(ex.Message); return false; }
    }

    private static void CheckFbwHandles(Action<bool, string> check)
    {
        const byte model = AircraftProfile.FlyByWire;
        var fields = AircraftTelemetry.Fields(model);
        check(fields[AircraftTelemetry.FbwFlaps] == "L:A32NX_FLAPS_HANDLE_INDEX" &&
            fields[AircraftTelemetry.FbwParking] == "L:A32NX_PARK_BRAKE_LEVER_POS" &&
            fields[AircraftTelemetry.FbwReady] == "L:A32NX_IS_READY" &&
            AircraftTelemetry.Fields(AircraftProfile.IniBuilds).Length == 31, "专用变量顺序或机型隔离错误");
        long now = 1000;
        var events = new List<(uint Id, uint Data)>();
        using var output = new SimConnectOutput((id, data) => events.Add((id, data)), () => now);
        var source = output.TestAircraft;
        source.SetIdentity("FlyByWire_A320_NEO");
        var idle = new Protocol.State(1, model << 3, 0, 0, 0, 0, 0, 0, 0, 1234);
        var retract = idle with { Buttons = 0x4600 };
        void Feed(double flap, double park)
        {
            source.Record(model, AircraftTelemetry.FbwReady, 1);
            source.Record(model, AircraftTelemetry.FbwFlaps, flap);
            source.Record(model, AircraftTelemetry.FbwParking, park);
        }
        Protocol.Telemetry Tick(Protocol.State state)
        {
            events.Clear();
            output.Apply(state);
            output.TestTick();
            return output.BuildTelemetry((int)now);
        }
        output.TestPanelValue(7, 2);
        output.TestPanelValue(13, 1);
        var missing = Tick(retract);
        check(missing.FlapsCount == 0 && missing.FlapsIndex == 255 && (missing.EngineFlags & 32) == 0 &&
            events.Count == 0, "专用反馈缺失时误用通用值或发送了指令");
        Feed(0, 0);
        Tick(retract);
        check(events.Count == 0, "反馈恢复不能重放之前被拒绝的目标");
        var clean = Tick(idle);
        check(clean.FlapsCount == 5 && clean.FlapsIndex == 0 && (clean.SystemFlags & 4) == 0 &&
            (clean.SystemFlags & 128) != 0 && (clean.EngineFlags & 32) != 0 && events.Count == 0,
            "通用值 2 或驻车指示覆盖了座舱手柄");
        Feed(2, 0);
        var before = Tick(retract);
        check(events.SequenceEqual([(11u, 0u), (22u, 1u)]) && (before.EngineFlags & 192) == 0,
            "从二档收起与驻车开启必须分别立即提交，不能提前确认");
        now += 30;
        Feed(0, 0);
        var partial = Tick(retract);
        check((partial.EngineFlags & 192) == 64 && events.Count == 0, "襟翼确认影响驻车");
        now += 170;
        Feed(0, 0);
        Tick(retract);
        check(events.SequenceEqual([(41u, 0u)]), "驻车应补发明确的开启指令");
        now += 20;
        Feed(0, 1);
        var done = Tick(retract);
        var bytes = new byte[Protocol.TelemetrySize];
        Protocol.EncodeTelemetry(done, bytes);
        check(bytes[33] == 0 && (bytes[3] & 132) == 132 && bytes[46] == 224 &&
            Protocol.TryDecodeTelemetry(bytes, out var back) && done == back, "双手柄确认位往返错误");
        var off = retract with { Buttons = 0x4200 };
        Tick(off);
        check(events.SequenceEqual([(22u, 0u)]), "驻车快速关闭被合并丢失");
        var reverse = Tick(retract);
        check(events.SequenceEqual([(22u, 1u)]) && (reverse.EngineFlags & 128) == 0, "同一旧样本错误确认反向操作");
        now += 10;
        Feed(0, 1);
        check((Tick(retract).EngineFlags & 128) != 0, "反向驻车未在新回读后确认");
        Tick(idle);
        for (int target = 0; target < 5; target++)
        {
            // 模拟正常飞行时每半秒刷新的机模身份，避免本轮累计时间触发切机保护。
            source.SetIdentity("FlyByWire_A320_NEO");
            var cmd = idle with { Buttons = 0x4000, Aux = (ushort)(target << 10) };
            now += 10;
            Feed((target + 2) % 5, 0);
            Tick(cmd);
            check(events.SequenceEqual([((new uint[] { 11, 25, 26, 27, 12 })[target], 0u)]), "五档事件映射错误");
            now += 200;
            Feed((target + 2) % 5, 0);
            Tick(cmd);
            check(events.SequenceEqual([(32u, (uint)(target * 4096))]), $"备用襟翼目标 {target} 绝对值错误");
            now += 200;
            Tick(cmd);
            check(events.Count == 0, "同一目标不应无限补发");
        }
        source.SetIdentity("FlyByWire_A320_NEO");
        Feed(1.5, 0);
        check(Tick(idle).FlapsCount == 0, "非整数档位误报");
        Feed(2, double.NaN);
        check((Tick(idle).EngineFlags & 32) == 0, "驻车非有限值必须失效");
        Feed(2, 0);
        source.Record(model, AircraftTelemetry.FbwReady, 0);
        check(Tick(retract).FlapsCount == 0 && events.Count == 0, "加载期间不允许把默认零当作手柄");
        Tick(idle);
        Feed(2, 0);
        Tick(retract);
        now += 501;
        events.Clear();
        output.TestTick();
        check(events.Count == 0, "断线时不应自动切换驻车或襟翼");
        check(Tick(retract).FlapsCount == 0 && events.Count == 0, "过期反馈不能再发命令");
        Feed(2, 0);
        Tick(idle with { Session = 4321 });
        check(events.Count == 0, "重连后重放了旧目标");
        source.SetIdentity("Cessna 172");
        Feed(2, 0);
        check(Tick(retract).FlapsCount == 0 && events.Count == 0, "机模不匹配时不得发送或显示");
        source.SetIdentity("FlyByWire_A320_NEO");
        Feed(2, 1);
        Tick(idle);
        Tick(off);
        now += 201;
        Feed(2, 1);
        Tick(off);
        check(events.SequenceEqual([(32u, 0u), (42u, 0u)]), "补发收起与解除驻车必须指定绝对目标零");
        Tick(idle);
        Tick(idle with { Buttons = 0x4016, Aux = 5 << 10 });
        check(events.Count == 0, "越界目标或旧按键不应触发翻转");
        Console.WriteLine("A32NX 手柄隔离、五档双路径、驻车反向操作、独立确认和失效保护通过");
    }
}
