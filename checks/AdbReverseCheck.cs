using AirYoke.Bridge;
using AirYoke.Bridge.Link;

namespace AirYoke;

// 所有 ADB 响应均由脚本提供，测试不枚举、不连接真实设备。
internal static class AdbReverseCheck
{
    private const string Header = "List of devices attached\r\n";
    private const string Wireless = "192.0.2.21:38975";
    private const string Usb = "mockUSB";
    private const string Mdns = "adb-demo-123._adb-tls-connect._tcp";
    private static readonly string Endpoint = $"tcp:{Protocol.Port}";

    private static void Check(bool ok, string why)
    {
        if (!ok) throw new InvalidOperationException("ADB: " + why);
    }

    public static async Task Run()
    {
        var log = new List<string>();
        var calls = new List<string>();
        string? path = null;
        string devices = Header, mappings = "";
        bool live = false;
        int failAt = 0, connectAt = 0;
        Task<(int, string)> Script(string file, string[] args, CancellationToken token)
        {
            token.ThrowIfCancellationRequested();
            Check(file == path, "unexpected executable");
            calls.Add(string.Join(' ', args));
            if (calls.Count == connectAt) live = true;
            if (calls.Count == failAt) return Task.FromResult((1, Wireless));
            return Task.FromResult((0, calls.Count switch { 1 => devices, 2 => mappings, _ => "" }));
        }
        using var adb = new AdbReverse(log.Add, () => live, () => path, Script);
        async Task Expect(bool active, params string[] commands)
        {
            calls.Clear();
            await adb.CheckAsync(CancellationToken.None);
            Check(commands.SequenceEqual(calls), "unexpected command or wrong target");
            Check(adb.IsActive == active, "incorrect mapping status");
        }
        const string scan = "devices -l";
        string List(string selector) => $"{selector} reverse --list";
        string Create(string selector) => $"{selector} reverse --no-rebind {Endpoint} {Endpoint}";

        await Expect(false);
        Check(adb.AdbMissing, "missing adb");
        path = "mock-platform-tools";
        for (int i = 0; i < 100; i++) await Expect(false, scan);
        Check(!adb.AdbMissing && log.Count == 2, "automatic rediscovery, deduplicated logs");

        foreach (var response in new[] {
            "", "bad header\n" + Usb + " device", Header + Usb, Header + Usb + "\toffline",
            Header + Wireless + " unauthorized", Header + Usb + " no permissions",
            Header + Usb + " device transport_id:0", Header + Usb + " device transport_id:bad",
            Header + Usb + " device\n" + Wireless + " device",
            Header + Wireless + " device\n" + Usb + " offline",
            Header + Mdns + " unauthorized\n" + Usb + " device",
        })
        {
            devices = response;
            await Expect(false, scan);
        }

        // 切换 USB / IP / mDNS，旧版设备列表缺少 transport_id 时也绑定本次选出的序列号。
        foreach (var (device, selector) in new[] {
            (Usb + "\tdevice", "-s " + Usb),
            (Wireless + "  device product:mock transport_id:18", "-t 18"),
            (Mdns + "\tdevice", "-s " + Mdns),
            ("[2001:db8::1]:44111 device transport_id:23", "-t 23"),
        })
        {
            devices = Header + device + "\r\n\r\n";
            mappings = "UsbFfs tcp:5555 tcp:5555\n";
            await Expect(true, scan, List(selector), Create(selector));
            Check(log[^1].Contains("无线") == !device.StartsWith(Usb), "wrong transport label");
            mappings = $"UsbFfs {Endpoint} {Endpoint}\r\n";
            await Expect(true, scan, List(selector));
            mappings = $"{Endpoint} {Endpoint}\n";
            await Expect(true, scan, List(selector));
            mappings = $"UsbFfs {Endpoint} tcp:8123";
            await Expect(false, scan, List(selector));
            mappings = "unexpected";
            await Expect(false, scan, List(selector));
        }

        devices = Header + Wireless + " device transport_id:51";
        mappings = "";
        const string selected = "-t 51";
        for (failAt = 1; failAt <= 3; failAt++)
            await Expect(false, new[] { scan, List(selected), Create(selected) }[..failAt]);
        failAt = 0;
        live = true;
        await Expect(false);
        live = false;
        connectAt = 1;
        await Expect(false, scan);
        live = false;
        connectAt = 2;
        await Expect(false, scan, List(selected));
        live = false;
        connectAt = 0;
        await Expect(true, scan, List(selected), Create(selected));
        live = true;
        await Expect(true);
        Check(log.All(s => !s.Contains(Usb) && !s.Contains(Wireless) && !s.Contains(Mdns) &&
            !s.Contains("2001:db8") && !s.Contains(path)), "private device information in log");

        int attempt = 0;
        using var retry = new AdbReverse(log.Add, null, () => path, async (_, _, token) =>
        {
            if (++attempt == 1) await Task.Delay(Timeout.Infinite, token);
            if (attempt == 2) throw new IOException(Wireless);
            return (0, attempt switch { 3 => devices, 4 => $"{Endpoint} {Endpoint}", _ => "unexpected" });
        }, timeoutMs: 20);
        await retry.CheckAsync(CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(5));
        Check(!retry.IsActive && log[^1].Contains("超时"), "hung command");
        await retry.CheckAsync(CancellationToken.None);
        Check(!retry.IsActive && !log[^1].Contains(Wireless), "recoverable I/O error");
        await retry.CheckAsync(CancellationToken.None);
        Check(retry.IsActive && attempt == 4, "recovery after timeout and I/O error");

        var started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var stopped = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        int launches = 0;
        using var worker = new AdbReverse(log.Add, null, () => path, async (_, _, token) =>
        {
            Interlocked.Increment(ref launches);
            started.TrySetResult();
            try { await Task.Delay(Timeout.Infinite, token); }
            finally { stopped.TrySetResult(); }
            return (0, devices);
        });
        worker.Start();
        worker.Start();
        await started.Task.WaitAsync(TimeSpan.FromSeconds(5));
        worker.Dispose();
        worker.Dispose();
        await stopped.Task.WaitAsync(TimeSpan.FromSeconds(2));
        Check(launches == 1, "single worker with cancellation");
        Console.WriteLine("ADB reverse: USB, wireless, device selection, conflicts, live sessions, retry and timeout PASS (mock)");
    }
}
