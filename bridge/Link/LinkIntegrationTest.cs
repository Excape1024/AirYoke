using System.Net;
using System.Net.Sockets;
using System.Text.Json;
using AirYoke.Bridge.Desktop;

namespace AirYoke.Bridge.Link;

/// <summary>真实本机 UDP/TCP 与桥接运行时交互；空转且不启动 ADB。</summary>
internal static class LinkIntegrationTest
{
    internal static async Task<int> Run()
    {
        await using var runtime = new BridgeRuntime(true, false, true, false);
        runtime.Start();
        using var timeout = new CancellationTokenSource(8000);
        var token = timeout.Token;
        try
        {
            await Task.Delay(150, token);
            using var udp = new UdpClient(new IPEndPoint(IPAddress.Loopback, 0));
            var target = new IPEndPoint(IPAddress.Loopback, Protocol.Port);
            var state = new Protocol.State(1, Protocol.FlagLinkProbe, 0, 0, 0, 0, 0, 0,
                unchecked((int)Environment.TickCount64), 20001);
            var packet = new byte[Protocol.StateSize]; Protocol.EncodeState(state, packet);
            await udp.SendAsync(packet, target, token);
            Protocol.Telemetry reply;
            do { var bytes = await udp.ReceiveAsync(token); if (!Protocol.TryDecodeTelemetry(bytes.Buffer, out reply)) continue; }
            while (reply.AckSession != state.Session);
            if (reply.AckSeq != 1) throw new InvalidOperationException("UDP 握手确认错误");
            state = state with { Seq = 2, Flags = Protocol.FlagYokeEnabled | Protocol.FlagCalibrated, Aileron = 1234, TimestampMs = unchecked((int)Environment.TickCount64), RequestId = 7 };
            Protocol.EncodeState(state, packet); await udp.SendAsync(packet, target, token);
            do { var bytes = await udp.ReceiveAsync(token); Protocol.TryDecodeTelemetry(bytes.Buffer, out reply); }
            while (reply.AckRequestId != 7);
            if ((reply.SystemFlags & 1) != 0) throw new InvalidOperationException("空转不能伪造模拟器就绪");
            await Task.Delay(40, token);
            if (runtime.Snapshot.State.Aileron != 1234) throw new InvalidOperationException("操纵快照未抵达运行时");
            // 真实连接仍活跃时，第二通道不得夺取控制权。
            using var tcp = new TcpClient(); await tcp.ConnectAsync(IPAddress.Loopback, Protocol.Port, token);
            var other = state with { Session = 20002, Seq = 1, Flags = Protocol.FlagLinkProbe, TimestampMs = unchecked((int)Environment.TickCount64) };
            Protocol.EncodeState(other, packet); await tcp.GetStream().WriteAsync(packet, token);
            await Task.Delay(50, token);
            if (runtime.Snapshot.State.Session != 20001) throw new InvalidOperationException("活动会话被另一通道抢占");
            await Task.Delay(550, token);
            other = other with { Seq = 2, TimestampMs = unchecked((int)Environment.TickCount64) };
            Protocol.EncodeState(other, packet);
            // 刻意制造碎片和噪声，验证真实流通道的重同步。
            await tcp.GetStream().WriteAsync(new byte[] { 9, 8, 7 }, token);
            await tcp.GetStream().WriteAsync(packet.AsMemory(0, 11), token);
            await tcp.GetStream().WriteAsync(packet.AsMemory(11), token);
            var feedback = new byte[Protocol.TelemetrySize];
            await tcp.GetStream().ReadExactlyAsync(feedback, token);
            if (!Protocol.TryDecodeTelemetry(feedback, out reply) || reply.AckSession != 20002)
                throw new InvalidOperationException("TCP 回退握手或分包失败");
            foreach (CloseAction action in Enum.GetValues<CloseAction>())
            {
                var saved = JsonSerializer.Serialize(new DesktopSettings { CloseAction = action });
                if (JsonSerializer.Deserialize<DesktopSettings>(saved)?.CloseAction != action)
                    throw new InvalidOperationException("关闭偏好序列化失败");
            }
            Console.WriteLine("本机集成测试通过：UDP 双向确认、空转隔离、双路仲裁、TCP 回退、噪声碎片、关闭偏好序列化");
            return 0;
        }
        catch (Exception e) { Console.Error.WriteLine($"本机集成测试失败：{e}"); return 1; }
    }
}
