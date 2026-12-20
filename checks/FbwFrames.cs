using AirYoke.Bridge;
using AirYoke.Bridge.Link;
using AirYoke.Bridge.Sim;

namespace AirYoke;

// 使用手机端编码的字节流和内存事件接收器。只在独立检查程序中编译。
internal static class FbwFrames
{
    internal static int Verify(string input, string output)
    {
        var bytes = File.ReadAllBytes(input);
        var decoder = new StateStreamDecoder();
        var gate = new InputGate();
        var events = new List<(uint Id, uint Data)>();
        long now = 1000;
        using var sim = new SimConnectOutput((id, data) => events.Add((id, data)), () => now);
        var source = sim.TestAircraft;
        var buffer = new byte[Protocol.TelemetrySize];
        using var result = new FileStream(output, FileMode.CreateNew);
        int frames = 0;
        uint[] ids = [11, 25, 26, 27, 12];
        void Feed(int flaps, int park)
        {
            source.SetIdentity("FlyByWire_A320_NEO");
            source.Record(2, AircraftTelemetry.FbwReady, 1);
            source.Record(2, AircraftTelemetry.FbwFlaps, flaps);
            source.Record(2, AircraftTelemetry.FbwParking, park);
            sim.TestPanelValue(7, 2);
            sim.TestPanelValue(13, 1 - park);
        }
        void Receive(Protocol.State state)
        {
            now = 1000 + state.TimestampMs;
            if (!gate.Accept("蓝牙", state, now) || state.Aircraft != 2)
                throw new InvalidDataException("跨端指令或机型错误");
            if ((state.Flags & Protocol.FlagLinkProbe) != 0) return;
            int flap = frames % 5, park = frames % 2;
            Feed((flap + 2) % 5, 1 - park);
            events.Clear();
            sim.Apply(gate.Last);
            sim.TestTick();
            if (!events.SequenceEqual([(ids[flap], 0u), (22u, (uint)park)]))
                throw new InvalidDataException($"第 {frames} 帧控制事件不一致");
            now += 10;
            Feed(flap, park);
            sim.TestTick();
            var t = sim.BuildTelemetry(++frames);
            // 模拟已连接的基础飞行数据。手柄、确认位均取自真实桥接实现。
            Protocol.EncodeTelemetry(t with { SystemFlags = (byte)(t.SystemFlags | 1),
                AckSession = state.Session, AckSeq = state.Seq, EchoTimestampMs = state.TimestampMs }, buffer);
            result.Write(buffer);
        }
        for (int i = 0; i < bytes.Length; i += 17)
            decoder.Feed(bytes.AsSpan(i, Math.Min(17, bytes.Length - i)), Receive);
        if (frames != 100) throw new InvalidDataException($"只收到 {frames} 帧");
        Console.WriteLine("100 帧手机指令经字节流解析、会话过滤、模拟事件与双手柄确认检查通过");
        return 0;
    }
}
