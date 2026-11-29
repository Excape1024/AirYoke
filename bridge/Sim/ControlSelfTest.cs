namespace AirYoke.Bridge.Sim;

/** 验证实际输出类的事件序列，不加载原生库，也不驱动飞机。 */
internal static class ControlSelfTest
{
    public static bool Run()
    {
        long now = 1000;
        var events = new List<(uint Id, uint Data)>();
        using var output = new SimConnectOutput((id, data) => events.Add((id, data)), () => now);
        var state = new Protocol.State(1, 4, 0, 0, 0, -32767, 0x6F00, 5119, 0);
        output.Apply(state); output.TestTick();
        bool Has(uint id, uint data) => events.Contains((id, data));
        void Require(bool condition, string message) { if (!condition) throw new InvalidOperationException(message); }
        try
        {
            Require(Has(7, 1), "未校准也应能使用独立的反推操作");
            Require(Has(20, 16383) && Has(21, 16383), "双轮刹车应完全按下");
            Require(Has(22, 1) && Has(24, 0) && Has(23, 16383) && Has(12, 0), "辅助字段映射错误");
            events.Clear();
            output.Apply(state with { Throttle = 0, Buttons = 0, Aux = 0 }); output.TestTick();
            Require(Has(7, 0) && Has(4, unchecked((uint)-16383)), "反推释放应关闭保持并回慢车");
            Require(Has(20, unchecked((uint)-16383)) && Has(21, unchecked((uint)-16383)), "刹车释放不能发轴中点");
            events.Clear();
            output.Apply(state); output.TestTick(); events.Clear(); now += 501; output.TestTick();
            Require(Has(7, 0) && Has(20, unchecked((uint)-16383)), "断线看门狗应释放反推和刹车");
            Require(!events.Any(e => e.Id == 5 || e.Id == 23), "断线不能重复反推或减速板指令");
            events.Clear(); output.TestTick();
            Require(events.Count == 0, "失联释放后应停止写入操纵面");
            output.Apply(state with { Throttle = 29162, Buttons = 0, Aux = 0 }); output.TestTick();
            Require(events.Any(e => e.Id == 4 && e.Data > 12770 && e.Data < 12790), "CL 目标必须保持在约 89% 而非零");
            events.Clear(); output.Apply(state with { Flags = 0, Throttle = 0, Buttons = 0 }); output.TestTick();
            Require(!events.Any(e => e.Id == 4), "交还后不能持续写零油门");
            // 自动驾驶断开采用独立位和关闭事件，不得复用开关切换。
            var disconnect = state with { Flags = 0, Throttle = 0, Buttons = Protocol.ButtonApDisconnect, Aux = 0 };
            var packet = new byte[Protocol.StateSize];
            Protocol.EncodeState(disconnect, packet);
            Require(Protocol.TryDecodeState(packet, out var decoded) && decoded.Equals(disconnect), "断开指令协议往返失败");
            events.Clear(); output.Apply(disconnect); output.TestTick();
            Require(Has(28, 0) && !events.Any(e => e.Id == 13 || e.Id == 4), "断开必须只发送关闭事件，不得切换或写油门");
            events.Clear(); now += 20; output.Apply(disconnect); output.TestTick();
            Require(!events.Any(e => e.Id == 28), "断开重发应限制在10Hz以内");
            now += 80; output.Apply(disconnect); output.TestTick();
            Require(events.Count(e => e.Id == 28) == 1 && !events.Any(e => e.Id == 13), "断开重发不得重新接通");
            events.Clear(); output.Apply(disconnect with { Buttons = 0 }); now += 100; output.TestTick();
            Require(!events.Any(e => e.Id == 28), "发送窗口结束后必须停止断开指令");
            events.Clear(); output.Apply(disconnect with { Buttons = Protocol.ButtonApDisconnect | ButtonMask.Autopilot }); output.TestTick();
            Require(Has(28, 0) && !events.Any(e => e.Id == 13), "同时收到开关与断开时必须以断开为准");
            events.Clear(); now += 501; output.TestTick();
            Require(!events.Any(e => e.Id == 28), "断线看门狗不能重发断开指令");
            events.Clear(); output.Apply(disconnect with { Buttons = 0 }); output.TestTick();
            Require(!events.Any(e => e.Id == 28), "重连后无新请求不能重放断开指令");
            var telemetry = output.BuildTelemetry(42);
            Require((telemetry.SystemFlags & Protocol.SystemApDisconnectSupported) != 0, "必须公布断开能力位");
            var telemetryPacket = new byte[Protocol.TelemetrySize];
            Protocol.EncodeTelemetry(telemetry, telemetryPacket);
            Require(Protocol.TryDecodeTelemetry(telemetryPacket, out var telemetryBack) && telemetryBack.Equals(telemetry), "能力位遥测往返失败");
            // 协议六关闭体感只归零一次，持续释放不得反复争抢其他控制器。
            var active = new Protocol.State(100, Protocol.FlagCalibrated | Protocol.FlagYokeEnabled,
                10000, 12000, 5000, 0, 0, 0, 0, 123);
            events.Clear(); output.Apply(active); output.TestTick();
            Require(events.Any(e => e.Id == 1 && e.Data != 0) && events.Any(e => e.Id == 2 && e.Data != 0), "体感启用未输出轴量");
            events.Clear(); output.Apply(active with { Flags = Protocol.FlagCalibrated, Rudder = 0 }); output.TestTick();
            Require(Has(1, 0) && Has(2, 0) && Has(3, 0), "关闭体感与方向舵未归零");
            events.Clear(); output.TestTick();
            Require(!events.Any(e => e.Id is 1 or 2 or 3), "关闭后仍持续写轴");
            output.Apply(active); output.TestTick(); events.Clear();
            var release = active with { Seq = 101, Flags = Protocol.FlagRelease };
            output.Apply(release); output.TestTick();
            Require(Has(1, 0) && Has(2, 0) && Has(3, 0), "主动释放未归零");
            events.Clear(); output.Apply(release with { Seq = 102 }); output.TestTick();
            Require(events.Count == 0, "重复释放不能继续争抢操纵轴");
            // 前轮轴使用手机方向舵输入，但正负方向与方向舵事件不同。
            var taxi = active with { Flags = (byte)(Protocol.FlagCalibrated | (AircraftProfile.Generic << 3)),
                Elevator = 0, Aileron = 0, Rudder = 32767 };
            events.Clear(); output.Apply(taxi); output.TestTick();
            Require(Has(33, 16384) && Has(3, unchecked((uint)-16383)), "右转必须同时输出右前轮与原有方向舵");
            Require(!events.Any(e => e.Id is 1 or 2), "关闭体感仍可使用触控转向，但不能输出体感轴");
            events.Clear(); output.Apply(taxi with { Rudder = -32767 }); output.TestTick();
            Require(Has(33, unchecked((uint)-16384)) && Has(3, 16383), "左转前轮轴方向或满量程错误");
            events.Clear(); output.Apply(taxi with { Rudder = 16384 }); output.TestTick();
            Require(Has(33, 8192), "前轮转向必须保留连续舵量，不能变成全开全关");
            events.Clear(); output.Apply(taxi with { Rudder = 0 }); output.TestTick();
            Require(Has(33, 0) && Has(3, 0), "松手必须让前轮和方向舵同时回中");
            events.Clear(); output.TestTick();
            Require(!events.Any(e => e.Id is 3 or 33), "松手回中后不能持续争抢转向轴");

            output.Apply(taxi); output.TestTick(); events.Clear();
            output.Apply(taxi with { Flags = (byte)(AircraftProfile.Generic << 3) }); output.TestTick();
            Require(Has(33, 0), "失去校准后必须释放前轮转向");
            events.Clear(); output.TestTick();
            Require(!events.Any(e => e.Id == 33), "未校准不能继续输出前轮转向");

            output.Apply(taxi); output.TestTick(); events.Clear(); now += 501; output.TestTick();
            Require(Has(33, 0) && Has(3, 0), "输入超时必须释放前轮和方向舵");
            events.Clear(); output.TestTick();
            Require(events.Count == 0, "超时释放后不能继续输出旧转向");
            output.Apply(taxi); output.TestTick(); events.Clear();
            output.Apply(taxi with { Flags = Protocol.FlagRelease }); output.TestTick();
            Require(Has(33, 0), "主动释放必须让前轮回中");
            events.Clear(); output.Apply(taxi with { Flags = Protocol.FlagRelease }); output.TestTick();
            Require(events.Count == 0, "重复主动释放不能持续写入前轮轴");

            foreach (byte profile in new[] { AircraftProfile.Asobo, AircraftProfile.IniBuilds, AircraftProfile.FlyByWire })
            {
                output.Apply(taxi); output.TestTick(); events.Clear();
                var dedicated = taxi with { Flags = (byte)(Protocol.FlagCalibrated | (profile << 3)) };
                output.Apply(dedicated); output.TestTick();
                Require(events.Count(e => e.Id == 33) == 1 && Has(33, 0), "退出通用模式必须只释放一次前轮轴");
                events.Clear(); output.Apply(dedicated); output.TestTick();
                Require(!events.Any(e => e.Id == 33) && Has(3, unchecked((uint)-16383)), "专用模式不能新增前轮输出或改变方向舵");
            }

            output.Apply(taxi); output.TestTick(); events.Clear(); output.ResetForAircraftLoad();
            now += 501; output.TestTick();
            Require(events.Count == 0, "加载新飞机不能重放旧转向");
            output.Apply(taxi with { Rudder = 0 }); output.TestTick();
            Require(!events.Any(e => e.Id == 33), "不能把旧飞机的前轮释放指令写到新飞机");
            events.Clear(); output.Apply(taxi); output.TestTick();
            Require(Has(33, 16384), "新飞机收到新的有效输入后应可转向");
            Console.WriteLine("通用前轮转向、方向、回中、释放及模式隔离自检通过");
            return true;
        }
        catch (InvalidOperationException ex) { Console.Error.WriteLine(ex.Message); return false; }
    }
}
