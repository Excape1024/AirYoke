using System.Net;
using System.Net.Sockets;
using System.Threading.Channels;
using AirYoke.Bridge;
using AirYoke.Bridge.Link;

namespace AirYoke;

/// <summary>真实回环套接字。只在写入边界注入背压和迟到故障，测试无需 ADB 或模拟器。</summary>
internal static class TcpServerCheck
{
    internal static async Task<int> Run()
    {
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        await Task.WhenAll(Ownership(stop.Token), BackPressure(stop.Token), Timeouts(stop.Token));
        Console.WriteLine("ADB TCP 检查通过：探测保护、同流重握手、慢写覆盖、旧连接故障隔离、读写超时与连续重连");
        return 0;
    }

    private static void Require(bool ok, string message)
    {
        if (!ok) throw new InvalidOperationException(message);
    }

    private static async Task<TcpClient> Open(TcpServer server, CancellationToken token)
    {
        var client = new TcpClient { NoDelay = true };
        await client.ConnectAsync(IPAddress.Loopback, server.Port, token);
        return client;
    }

    private static byte[] Frame(int session, int seq, byte flags = Protocol.FlagLinkProbe)
    {
        var bytes = new byte[Protocol.StateSize];
        Protocol.EncodeState(new Protocol.State(seq, flags, 0, 0, 0, 0, 0, 0,
            unchecked((int)Environment.TickCount64), session), bytes);
        return bytes;
    }

    private static Protocol.Telemetry Ack(int session, int seq) =>
        default(Protocol.Telemetry) with { Seq = seq, AckSession = session, AckSeq = seq };

    private static async Task Read(TcpClient client, int session, int seq, CancellationToken token)
    {
        var packet = new byte[Protocol.TelemetrySize];
        await client.GetStream().ReadExactlyAsync(packet, token);
        Require(Protocol.TryDecodeTelemetry(packet, out var reply) && reply.AckSession == session &&
            reply.Seq == seq, $"遥测串线或积压，预期 {session}/{seq}，收到 {reply.AckSession}/{reply.Seq}");
    }

    private static async Task Ownership(CancellationToken token)
    {
        var gate = new InputGate();
        var accepted = Channel.CreateUnbounded<Protocol.State>();
        using var server = new TcpServer(s =>
        {
            if (gate.Accept("ADB", s, Environment.TickCount64)) accepted.Writer.TryWrite(s);
        }, _ => { }, 0);
        Require(server.Start(), "回环监听失败");
        using var first = await Open(server, token);
        var stream = first.GetStream();
        await stream.WriteAsync(Frame(99, 1, Protocol.FlagLinkProbe | Protocol.FlagThrottleEngaged), token);
        await stream.WriteAsync(Frame(10, 1, Protocol.FlagLinkProbe | Protocol.FlagCalibrated | 0x80), token);
        Require((await accepted.Reader.ReadAsync(token)).Session == 10, "首条连接没有完成握手");

        // 未探测的同一会话操纵帧若被转交，InputGate 可能把它当作仍在活动的原连接。
        using var second = await Open(server, token);
        var other = second.GetStream();
        await other.WriteAsync(Frame(10, 2, 0), token);
        await other.WriteAsync(Frame(0, 3), token);
        await other.WriteAsync(Frame(10, 4), token);
        await other.WriteAsync(Frame(20, 5), token);
        await Task.Delay(40, token);
        await stream.WriteAsync(Frame(10, 6, 0), token);
        Require((await accepted.Reader.ReadAsync(token)).Seq == 6, "未握手或竞争连接挤掉原通道");
        server.SendTelemetry(Ack(10, 6));
        await Read(first, 10, 6, token);

        // 超过旧会话活跃期后才允许切换。原物理连接仍开着，下一轮再在同一条流上更新会话。
        foreach (int session in new[] { 20, 30, 40 })
        {
            await Task.Delay(540, token);
            byte[] probe = Frame(session, 7);
            await other.WriteAsync(new byte[] { 0, 1, 2 }, token);
            await other.WriteAsync(probe.AsMemory(0, 12), token);
            await other.WriteAsync(probe.AsMemory(12), token);
            Require((await accepted.Reader.ReadAsync(token)).Session == session, "旧会话阻止重新握手");
            server.SendTelemetry(Ack(session - 10, 99));
            server.SendTelemetry(Ack(session, 7));
            await Read(second, session, 7, token);
            await other.WriteAsync(Frame(session, 8, 0), token);
            Require((await accepted.Reader.ReadAsync(token)).Seq == 8, "握手后操纵丢失");
        }
        Require(await stream.ReadAsync(new byte[1], token) == 0, "旧 TCP 未释放");
    }

    private static async Task BackPressure(CancellationToken token)
    {
        var received = Channel.CreateUnbounded<int>();
        var blocked = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var resume = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var stale = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var fail = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        using var server = new TcpServer(s => received.Writer.TryWrite(s.Session), _ => { }, 0)
        {
            TestWrite = async (stream, bytes, timeout) =>
            {
                Require(Protocol.TryDecodeTelemetry(bytes.Span, out var t), "发送缓冲区无效");
                if (t.Seq == 1)
                {
                    blocked.SetResult();
                    await resume.Task.WaitAsync(token);
                }
                if (t.Seq == 5001)
                {
                    stale.SetResult();
                    await fail.Task.WaitAsync(token);
                    throw new IOException("旧写入延迟失败");
                }
                await stream.WriteAsync(bytes, timeout);
            }
        };
        Require(server.Start(), "无法启动慢写检查");
        using var old = await Open(server, token);
        await old.GetStream().WriteAsync(Frame(11, 1), token);
        Require(await received.Reader.ReadAsync(token) == 11, "旧连接握手失败");
        server.SendTelemetry(Ack(11, 1));
        await blocked.Task.WaitAsync(token);
        for (int seq = 2; seq <= 5000; seq++) server.SendTelemetry(Ack(11, seq));
        resume.SetResult();
        await Read(old, 11, 1, token);
        await Read(old, 11, 5000, token);

        server.SendTelemetry(Ack(11, 5001));
        await stale.Task.WaitAsync(token);
        old.Dispose();
        while (server.Connected) await Task.Delay(1, token);
        for (int session = 12; session < 76; session++)
        {
            using var current = await Open(server, token);
            await current.GetStream().WriteAsync(Frame(session, 1), token);
            Require(await received.Reader.ReadAsync(token) == session, "旧接收回调污染新通道");
            if (session == 12)
            {
                fail.SetResult();
                await Task.Delay(25, token);
            }
            server.SendTelemetry(Ack(session, 5002));
            await Read(current, session, 5002, token);
            current.Dispose();
            while (server.Connected) await Task.Delay(1, token);
        }
    }

    private static async Task Timeouts(CancellationToken token)
    {
        var logs = Channel.CreateUnbounded<string>();
        var received = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        using var server = new TcpServer(_ => received.TrySetResult(), s =>
        {
            if (!s.Contains("探测帧")) logs.Writer.TryWrite(s);
        }, 0)
        {
            TestWrite = async (_, _, timeout) => await Task.Delay(Timeout.Infinite, timeout)
        };
        Require(server.Start(), "无法启动超时检查");
        using var slow = await Open(server, token);
        await slow.GetStream().WriteAsync(Frame(100, 1), token);
        await received.Task.WaitAsync(token);
        server.SendTelemetry(Ack(100, 1));
        Require((await logs.Reader.ReadAsync(token)).Contains("写入超过") && !server.Connected, "慢写未超时断开");
        using var idle = await Open(server, token);
        await idle.GetStream().WriteAsync(Frame(200, 2, 0), token);
        Require((await logs.Reader.ReadAsync(token)).Contains("未收到有效帧") && !server.Connected, "未握手连接未释放");
    }
}
