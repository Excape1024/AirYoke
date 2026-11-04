namespace AirYoke.Bridge.Link;

internal static class LinkSelfTest
{
    public static bool Run()
    {
        try
        {
            void Check(bool result, string message) { if (!result) throw new InvalidOperationException(message); }
            var probe = new Protocol.State(1, Protocol.FlagLinkProbe, 0, 0, 0, 0, 0, 0, 100, 123);
            var packet = new byte[Protocol.StateSize];
            Protocol.EncodeState(probe, packet);
            var decoder = new StateStreamDecoder();
            int frames = 0;
            decoder.Feed(new byte[] { 0, 1, 2 }, _ => frames++);
            decoder.Feed(packet.AsSpan(0, 11), _ => frames++);
            Check(frames == 0, "半包不得输出");
            decoder.Feed(packet.AsSpan(11), s => { Check(s == probe, "噪声后恢复失败"); frames++; });
            Check(frames == 1, "半包拼接失败");
            decoder.Feed(Enumerable.Range(0, 200).SelectMany(_ => packet).ToArray(), _ => frames++);
            Check(frames == 201, "大批数据导致解析丢包或溢出");
            var gate = new InputGate();
            Check(!gate.Accept("蓝牙", probe with { Flags = 0 }, 100), "未握手可操纵");
            Check(gate.Accept("蓝牙", probe, 100), "握手失败");
            Check(!gate.Accept("USB", probe with { Session = 456 }, 101), "双路抢占");
            Check(!gate.Accept("蓝牙", probe, 102), "重复序号通过");
            Check(!gate.Accept("蓝牙", probe with { Seq = 2, Flags = 0, ControlAgeMs = 201 }, 103), "过期控制通过");
            Check(gate.Accept("蓝牙", probe with { Seq = 2, Flags = Protocol.FlagYokeEnabled, SampleAgeMs = 101 }, 104), "新输入被拒");
            Check((gate.Last.Flags & Protocol.FlagYokeEnabled) == 0, "过期姿态未关闭");
            Check(gate.Accept("USB", probe with { Session = 456, TimestampMs = 1000 }, 1000), "超时不能回退");
            Check(!gate.Accept("蓝牙", probe with { TimestampMs = 2000 }, 2000), "旧会话重放");
            var wrapGate = new InputGate();
            Check(wrapGate.Accept("蓝牙", probe with { Seq = int.MaxValue }, 100), "回绕前握手失败");
            Check(wrapGate.Accept("蓝牙", probe with { Seq = int.MinValue, Flags = 0, TimestampMs = 101 }, 101), "序号回绕后新包被拒");
            Check(!wrapGate.Accept("蓝牙", probe with { Seq = int.MinValue + 1, TimestampMs = 101 }, 260), "积压包被接受");
            Check(wrapGate.Accept("蓝牙", probe with { Seq = int.MinValue + 2, TimestampMs = 261 }, 261), "积压后最新包未恢复");
            Console.WriteLine("协议七：分包、噪声、大缓冲、会话仲裁及过期输入自检通过");
            return true;
        }
        catch (Exception e) { Console.Error.WriteLine($"通信自检失败：{e.Message}"); return false; }
    }
}
