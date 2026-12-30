using AirYoke.Bridge;
using AirYoke.Bridge.Link;

namespace AirYoke;

/// <summary>使用合成单调时钟和单独目录，完全不接触用户已有飞行记录。</summary>
internal static class IncidentCheck
{
    private const int Session = 1910376013;
    private static readonly Protocol.State Input = new(1, 0x80 | Protocol.FlagThrottleEngaged,
        0, 0, 0, 21000, 0, 0, 100, Session);
    private static readonly Protocol.Telemetry Sim = default(Protocol.Telemetry) with
    {
        SystemFlags = 1 | Protocol.SystemThrottleStatus | Protocol.SystemThrottleWriting,
        Aircraft = 4, EngineFlags = 7, ThrottlePos = .61f, ThrottlePos2 = .60f,
        N1Left = 72.4f, N1Right = 71.8f, AltitudeFt = 2512.5f, AirspeedKt = 174, AckSession = Session
    };
    private static void Check(bool success, string why)
    {
        if (!success) throw new InvalidOperationException("连接异常记录：" + why);
    }

    internal static int Example(string root)
    {
        if (Directory.Exists(root)) throw new IOException("请指定新的示例目录");
        using (var recorder = new IncidentRecorder(_ => { }, root))
        {
            for (int t = -30000; t <= 15000; t += 20)
            {
                if (t == 0) recorder.Trigger(t + 30000, "合成演示 · 模拟 ADB 断流，非真实飞行记录");
                int sent = t >= 0 && t < 100 ? -20 : t;
                int seq = 5000 + sent / 10;
                var frame = Input with { Seq = seq, TimestampMs = 40000 + sent };
                var telemetry = Sim with { Seq = 1600 + t / 20, AckSeq = seq, EngineAgeMs = 10,
                    VerticalSpeedFpm = -540, AltitudeFt = 1200 - t * .009f, AirspeedKt = 145 };
                recorder.Sample(30000 + t, t < 100 ? "ADB" : "蓝牙", frame, telemetry,
                    inputAgeMs: t - sent, rejected: 0);
            }
        }
        var rows = File.ReadAllLines(Directory.GetFiles(root, "*.csv").Single());
        Check(rows.Length == 2252 && rows[1].StartsWith("-30000,ADB,") &&
            rows[^1].StartsWith("15000,BLUETOOTH,"), "示例窗口");
        return 0;
    }

    internal static void Run()
    {
        var root = Directory.CreateTempSubdirectory("AirYoke-Incident-").FullName;
        try
        {
            Window(Path.Combine(root, "window"));
            Edges(Path.Combine(root, "edges"));
            Retention(Path.Combine(root, "retention"));
            WriteFailure(Path.Combine(root, "failure"));
            Console.WriteLine("通信黑匣子检查通过，覆盖滚动窗口、异常合并、退出、脱敏、限额及磁盘故障");
        }
        finally { Directory.Delete(root, recursive: true); }
    }

    private static void Window(string root)
    {
        using (var recorder = new IncidentRecorder(_ => { }, root))
        {
            // 高频快照超过三次环形缓冲区容量，窗口边界按时间而非帧数确定。
            for (int i = 0; i <= 115_000; i++)
            {
                if (i == 100_000)
                {
                    Check(!Directory.Exists(root), "正常运行不应落盘");
                    recorder.Trigger(i, "主链路故障");
                }
                if (i == 100_500) recorder.Trigger(i, "接替已确认");
                var input = Input with { TimestampMs = i, Seq = i / 10 };
                var data = Sim with { AckSeq = input.Seq, EngineFlags = (byte)(i == 100_000 ? 5 : 7) };
                recorder.Sample(i, "ADB 有线", input, data, 17, 2, 0, i / 1000);
            }
        }
        var rows = File.ReadAllLines(Directory.GetFiles(root, "*.csv").Single());
        var report = File.ReadAllText(Directory.GetFiles(root, "*.txt").Single());
        Check(report.Contains("主链路故障") && report.Contains("500  接替已确认") &&
            !report.Contains("提前退出"), "触发事件或时间偏移不符");
        Check(rows.Length == 2252 && rows[1].StartsWith("-30000,ADB,7000,70000,7000,") &&
            rows[^1].StartsWith("15000,ADB,11500,115000,11500,"), "滚动窗口长度不符");
        int fields = rows[0].Split(',').Length;
        Check(rows.All(r => r.Split(',').Length == fields && !r.Contains(Session.ToString())), "CSV 列错位或泄露会话");
        var at = rows.Single(r => r.StartsWith("0,")).Split(',');
        Check(at[18] == "64.09" && at[20] == "61" && at[21] == "60" && at[22] == "" &&
            at[23] == "" && at[25] == "2512.5", "油门目标、有效杆位或缺失 N1 值错误");
    }

    private static void Edges(string root)
    {
        using var recorder = new IncidentRecorder(_ => { }, root);
        recorder.Sample(100, "ADB", Input, Sim, inputAgeMs: 0);
        recorder.Sample(300, "ADB", Input, Sim, inputAgeMs: 200);
        recorder.Sample(301, "ADB", Input, Sim, inputAgeMs: 201);
        recorder.Sample(330, "蓝牙", Input, Sim with { SystemFlags = Protocol.SystemThrottleRearm }, inputAgeMs: 0);
        recorder.Sample(850, "=malicious,example", Input, default, inputAgeMs: 520);
        for (int i = 0; i < 1000; i++) recorder.Trigger(860 + i, "关联异常");
        recorder.Dispose();
        recorder.Trigger(3000, "已退出");
        var report = File.ReadAllText(Directory.GetFiles(root, "*.txt").Single());
        foreach (var word in new[] { "提前退出", "油门输入超过", "切换至 BLUETOOTH", "重新接管",
            "模拟器回读中断", "会话超时", "未逐条列出" })
            Check(report.Contains(word), "缺少事件 " + word);
        Check(!report.Contains("已退出") && !report.Contains("malicious"), "退出后继续追加或输出了未经筛选的通道");
        var last = File.ReadAllLines(Directory.GetFiles(root, "*.csv").Single())[^1].Split(',');
        Check(last[1] == "NONE" && last[18] == "" && last[20] == "" && last[24] == "", "断流被伪装成零输入");
    }

    private static void Retention(string root)
    {
        Directory.CreateDirectory(root);
        for (int i = 0; i < 22; i++)
        {
            string stem = Path.Combine(root, $"AirYoke-Bridge-20240101-000000-000-{i:x8}");
            File.WriteAllText(stem + ".csv", "");
            File.WriteAllText(stem + ".txt", "");
        }
        var userFile = Path.Combine(root, "AirYoke-Bridge-我的笔记.txt");
        File.WriteAllText(userFile, "保留");
        using (var r = new IncidentRecorder(_ => { }, root)) r.Trigger(10, "数量限制");
        Check(Directory.GetFiles(root, "*.csv").Length == 20 && File.ReadAllText(userFile) == "保留",
            "数量限制失效或误删用户文件");
        using (var oversized = File.Create(Path.Combine(root, "AirYoke-Bridge-20240101-000000-000-deadbeef.csv")))
            oversized.SetLength(17 * 1024 * 1024);
        using (var r = new IncidentRecorder(_ => { }, root)) r.Trigger(15, "空间限制");
        Check(new DirectoryInfo(root).GetFiles().Sum(f => f.Length) < 16L * 1024 * 1024 &&
            !Directory.GetFiles(root, "*.part").Any(), "容量限制或临时文件清理失效");
    }

    private static void WriteFailure(string path)
    {
        File.WriteAllText(path, "用户数据");
        var logs = new List<string>();
        using (var r = new IncidentRecorder(logs.Add, path))
        {
            r.Trigger(0, "断流");
            r.Sample(15_100, "ADB", Input, Sim);
            r.Trigger(15_101, "再次断流");
        }
        Check(logs.Count(s => s.Contains("保存失败")) == 2 && File.ReadAllText(path) == "用户数据",
            "写失败影响后续记录或覆盖了原文件");
    }
}
