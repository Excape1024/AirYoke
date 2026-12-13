using AirYoke.Bridge.Link;

namespace AirYoke.Bridge.Sim;

/// <summary>虚拟单调时钟 + 实际输入门和输出泵，不需要模拟器。</summary>
internal static class FreshnessSelfTest
{
    internal static bool Run()
    {
        try
        {
            static void Check(bool ok, string reason)
            {
                if (!ok) throw new InvalidOperationException(reason);
            }
            var gate = new InputGate();
            var probe = new Protocol.State(1, Protocol.FlagLinkProbe, 0, 0, 0, 0, 0, 0, 100, 42);
            Check(gate.Accept("USB", probe, 1000), "握手");
            var idle = probe with { Seq = 2, Flags = AircraftProfile.Generic << 3, TimestampMs = 110 };
            var active = idle with {
                Flags = (AircraftProfile.Generic << 3) | Protocol.FlagCalibrated | Protocol.FlagYokeEnabled | Protocol.FlagThrottleEngaged,
                Elevator = 8000, Aileron = 12000, Rudder = 6000, Throttle = 32767, Buttons = 0x100
            };
            Check(gate.Accept("USB", active with { SampleAgeMs = 90 }, 1090), "触控仍有效");
            Check(gate.Last.SampleAgeMs == 170 && gate.Last.ControlAgeMs == 80 &&
                (gate.Last.Flags & Protocol.FlagYokeEnabled) == 0 && gate.Last.Aileron == 0, "网络积压没有计入姿态年龄");
            Check(!gate.Accept("USB", active with { Seq = 3, ControlAgeMs = 121 }, 1090), "过期触控获准进入");
            Check(gate.Accept("USB", active with { Seq = 4, ControlAgeMs = 120, SampleAgeMs = 20 }, 1090)
                && gate.Last.ControlAgeMs == 200 && gate.Last.SampleAgeMs == 100, "边界帧被错误丢弃");
            Check(gate.Accept("USB", active with { Seq = 5, SampleAgeMs = ushort.MaxValue }, 1090) &&
                gate.Last.SampleAgeMs == ushort.MaxValue, "年龄溢出");
            long now = 1000;
            var events = new List<(uint Id, uint Data)>();
            using var output = new SimConnectOutput((id, data) => events.Add((id, data)), () => now);
            void Tick(Protocol.State? frame = null)
            {
                events.Clear();
                if (frame.HasValue) output.Apply(frame.Value);
                output.TestTick();
            }
            bool Flag(byte flag) => (output.BuildTelemetry(1).SystemFlags & flag) != 0;
            bool Sent(uint id) => events.Any(e => e.Id == id);
            Tick(idle);
            now += 205; Tick();
            Check(!Flag(Protocol.SystemThrottleRearm), "空闲心跳不能触发油门锁");
            Tick(active with { SampleAgeMs = 5, ControlAgeMs = 10 });
            Check(Sent(4) && Flag(Protocol.SystemThrottleWriting) && Flag(Protocol.SystemThrottleStatus), "未回报写入");
            now += 95; Tick();
            Check(events.Any(e => e.Id == 1 && e.Data != 0), "100ms 姿态提前失效");
            now++; Tick();
            Check(events.Contains((1u, 0u)) && events.Contains((2u, 0u)) && Sent(4) && Sent(3), "101ms 姿态回中影响触控");
            now += 94; Tick();
            Check(!Sent(1) && !Sent(2) && Sent(4) && Sent(20), "200ms 触控边界或重复回中");
            now++; Tick();
            Check(!Sent(4) && events.Contains((3u, 0u)) && events.Contains((33u, 0u)) &&
                events.Contains((20u, unchecked((uint)-16383))) && !Flag(Protocol.SystemThrottleWriting)
                && Flag(Protocol.SystemThrottleRearm), "201ms 未停止正推或未释放瞬时控制");
            Tick(); Check(events.Count == 0, "重复释放");
            Tick(active); Check(!Sent(4), "断流后重放旧油门");
            Tick(idle); Tick(active); Check(Sent(4), "交还后无法重新接管");
            output.Apply(idle with { Flags = Protocol.FlagRelease });
            Tick(active); Check(!Sent(4) && Flag(Protocol.SystemThrottleRearm), "最新快照覆盖交还边沿");
            Tick(idle); Tick(active);
            now += 201; Tick(active);
            Check(!Sent(4) && Flag(Protocol.SystemThrottleRearm), "输出泵停顿期间错过超时");
            Tick(idle); Tick(active with { Throttle = -32767, Buttons = 0x700 });
            now += 201; Tick();
            Check(events.Contains((7u, 0u)) && !Sent(22) && !Sent(5), "过期后应收回反推且不动驻车");
            var bytes = new byte[Protocol.TelemetrySize];
            var view = output.BuildTelemetry(88);
            Protocol.EncodeTelemetry(view, bytes);
            Check(bytes.Length == 122 && bytes[2] == 8 && (bytes[3] & 0x70) == 0x50 &&
                Protocol.TryDecodeTelemetry(bytes, out var decoded) && decoded == view, "协议八油门状态往返错误");
            Console.WriteLine("2.2 输入时效、独立回中、油门写入确认、释放边沿与断流恢复自检通过");
            return true;
        }
        catch (Exception ex) { Console.Error.WriteLine($"2.2 自检失败：{ex.Message}"); return false; }
    }
}
