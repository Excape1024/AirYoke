using AirYoke.Bridge;
using AirYoke.Bridge.Sim;
using System.Runtime.InteropServices;
using System.Xml.Linq;

namespace AirYoke;

internal static class LandingCheck
{
    private static void Require(bool ok, string detail)
    {
        if (!ok) throw new InvalidOperationException($"着陆复盘测试失败 · {detail}");
    }

    private static Protocol.State State(int profile = 2) => new(7,
        (byte)(Protocol.FlagCalibrated | Protocol.FlagYokeEnabled | Protocol.FlagThrottleEngaged |
            (profile & 3) << 3 | (profile & 4) << 5),
        8192, -16384, 0, 16384, 0x100, 0, 0, 42);

    private static LandingFrame Frame(long ms, bool? ground = null) =>
        new(ms, ground ?? ms >= 0, 9 + Math.Max(0, -ms) * .006, 209 + Math.Max(0, -ms) * .006, ms < 0 ? -360 : 0,
            130, 126, 4, -1.5, ms == 0 ? 1.53 : 1, PhoneSample.Read(State(), 0));

    private static void Stream(LandingRecorder r, int start, int end, Func<int, LandingFrame>? make = null)
    {
        for (int i = start; i <= end; i += 20) r.Record(make == null ? Frame(i) : make(i));
    }

    private static void Inputs()
    {
        var s = State();
        var phone = PhoneSample.Read(s, 100);
        Require(phone.Elevator is > 24.9 and < 25.1 && phone.Aileron < -49.9 && phone.Profile == 2 &&
            phone.Brake == true && phone.Throttle > 49.9, "轴方向、机型与按键");
        Require(PhoneSample.Read(s, 101).Elevator == null && PhoneSample.Read(s, 200).Throttle != null &&
            PhoneSample.Read(s, 201) == default, "手机数据时效边界");
        Require(PhoneSample.Read(s with { SampleAgeMs = 95 }, 6).Aileron == null &&
            PhoneSample.Read(s with { ControlAgeMs = 191 }, 10) == default, "累计数据年龄");
        foreach (byte flag in new[] { Protocol.FlagRelease, Protocol.FlagLinkProbe })
            Require(PhoneSample.Read(s with { Flags = flag }, 0) == default, "探测与释放");
        Require(PhoneSample.Read(s with { Session = 0 }, 0) == default &&
            PhoneSample.Read(s with { Flags = 0 }, 0).Throttle == null &&
            PhoneSample.Read(s with { Flags = Protocol.FlagYokeEnabled }, 0).Elevator == null,
            "未连接、交还和未校准");
    }

    private static void Boundaries()
    {
        var clips = new List<LandingClip>();
        var recorder = new LandingRecorder(clips.Add);
        void Reject(string reason, Func<int, LandingFrame> make, int start = -8000)
        {
            Stream(recorder, start, 9000, make);
            recorder.End();
            Require(clips.Count == 0, reason);
        }

        Reject("地面滑行", t => Frame(t, true));
        Reject("复飞未接地", t => Frame(t, false));
        Reject("单帧误报", t => Frame(t, t == 0));
        Reject("不满五秒", t => Frame(t), -4980);
        Reject("未连接手机", t => Frame(t) with { Phone = default });
        Reject("地面低速", t => Frame(t) with { GroundKt = 10 });
        Reject("地面跳动", t => Frame(t) with { AglFt = 10 });
        Reject("缺少下降段", t => Frame(t) with { VerticalFpm = 0 });
        Reject("高度突变", t => Frame(t) with { AltitudeFt = t < 0 ? 100 : 8 });
        Reject("时间倒退", t => Frame(t) with { Ms = t < 0 ? t : t - 500 });
        Stream(recorder, -8500, -260); Stream(recorder, 0, 8100);
        Require(clips.Count == 0, "接地时遥测断流");

        Stream(recorder, -8000, 300);
        recorder.End(); recorder.End();
        Require(clips.Count == 1 && clips[0].Interrupted && clips[0].Offset(clips[0].Frames.Length - 1) == 300,
            "退出后仅提交一次已确认片段");
        clips.Clear();
        Stream(recorder, -5200, 8200, t => Frame(t, t == -300 || t >= 0 &&
            t is not (>= 300 and < 400) and not (>= 420 and < 520)) with
            { AglFt = t < -500 ? 120 : Frame(t).AglFt });
        Require(clips.Count == 1 && new LandingReport(clips[0]).Contacts.Count == 1,
            "地形突变与未满五秒的假接地不清空进近，多次短离地不能合并");
        clips.Clear();
        for (int lap = 0; lap < 12; lap++)
        {
            long origin = 25_000L * lap;
            Stream(recorder, -15000, 9000, t => Frame(t,
                t == -1600 || t >= 0 && t is not (>= 300 and < 380) and not (>= 900 and < 1400)
                and not (>= 2100 and < 2460)) with { Ms = t + origin });
        }
        Require(clips.Count == 12 && clips.All(c => new LandingReport(c).Contacts
            .Select(c.Offset).SequenceEqual(new long[] { 0, 1400, 2460 })), "连续起落、短抖动、两次弹跳");
    }

    private static void Sweep()
    {
        int count = 0;
        foreach (var hz in new[] { 10, 15, 20, 24, 30, 45, 50, 60, 75, 90, 120, 144, 165, 240, 360, 500 })
        {
            for (int seed = 0; seed < 100; seed++)
            {
                var rng = new Random(seed * 1000 + hz);
                int hits = 0;
                var profile = seed % 4 + 1;
                var phone = PhoneSample.Read(State(profile), 0);
                double speed = profile switch { 3 => 55, 4 => 154, _ => 132 };
                double height = profile switch { 3 => 4, 4 => 8, _ => 13 };
                double sink = 40 + rng.NextDouble() * 750;
                double peak = 1.05 + rng.NextDouble();
                var r = new LandingRecorder(clip =>
                {
                    hits++;
                    var report = new LandingReport(clip);
                    Require(!clip.Interrupted && clip.Frames[clip.Touch].Ms is >= 0 and < 160 &&
                        clip.Frames[clip.Touch - 1].VerticalFpm == -sink && report.PeakG == peak &&
                        clip.Frames[0].Phone.Profile == profile,
                        $"帧率 {hz} 随机种子 {seed}");
                    Require(report.Contacts.Count == 1 + seed % 2, "多帧率再接地");
                    Require(clip.Offset(0) is >= -20150 and < -19800 && clip.Offset(clip.Frames.Length - 1) >= 8000,
                        "前后窗口");
                });
                for (int t = -24000; t <= 9000; t += (int)Math.Round((.6 + rng.NextDouble() * .8) * 1000 / hz))
                {
                    bool ground = t >= 0 && (seed % 2 == 0 || t is < 400 or >= 1020);
                    double s = Math.Max(0, -t) / 1000.0;
                    double agl = height + Math.Min(4, s) * sink / 60 + Math.Max(0, s - 4) * speed / 14;
                    double v = s > 4 ? -60 * speed / 14 : s > 0 ? -sink : 0;
                    if (!ground && t >= 400)
                    {
                        double u = (t - 400) / 620.0;
                        agl += 4 * u * (1 - u);
                        v = 240 * (1 - 2 * u) / .62;
                    }
                    r.Record(Frame(t, ground) with
                    {
                        Phone = phone, GroundKt = speed, IasKt = speed + 5, VerticalFpm = v,
                        LoadG = t is >= 0 and < 160 ? peak : 1, AglFt = agl, AltitudeFt = 3500 + agl
                    });
                }
                r.End();
                Require(hits == 1, "每次着陆只产生一份记录");
                count++;
            }
        }
        Console.WriteLine($"着陆复盘 · 16 种帧率、四种手机模式、含时序抖动的 {count} 组着陆通过");
    }

    // 构造 SDK 公共头及 FLOAT64 载荷，走桥接的实际消息分发和手机状态锁。
    private static void Dispatch()
    {
        long now = 0;
        var clips = new List<LandingClip>();
        var logs = new List<string>();
        var feed = new LandingFeed(clips.Add, logs.Add, () => now);
        int events = 0;
        using var sim = new SimConnectOutput((_, _) => events++, () => now) { Landing = feed };
        const int size = 40 + 10 * 8;
        var ptr = Marshal.AllocHGlobal(size);
        void Put(int pos, int v) => Marshal.WriteInt32(ptr, pos, v);
        void Pause(int flags)
        {
            Put(8, (int)SimConnectApi.RECV_ID_EVENT); Put(16, LandingFeed.PauseEvent); Put(20, flags);
            sim.CheckDispatch(ptr, 24);
        }
        void Send(int t, int ground = -1, int count = 10, uint length = size, int definition = LandingFeed.Request,
            double slew = 0, double g = 1)
        {
            now = t + 30000;
            var frame = Frame(t);
            Put(0, (int)length); Put(8, (int)SimConnectApi.RECV_ID_SIMOBJECT_DATA);
            Put(12, LandingFeed.Request); Put(16, 0); Put(20, definition); Put(36, count);
            double[] v = [t < 0 ? 0 : ground, frame.AglFt, t < 0 ? -6 : 0, 135, 142, -3.4, 1.2, g, slew, frame.AltitudeFt];
            Marshal.Copy(v, 0, ptr + 40, v.Length);
            if (t <= -200) sim.Apply(State());
            sim.CheckDispatch(ptr, length);
        }
        try
        {
            Action[] breaks = [
                () => Send(-20, count: 9), () => Send(-20, length: size - 1),
                () => Send(-20, definition: 1), () => Send(-20, g: double.NaN),
                () => Send(-20, g: double.PositiveInfinity), () => Send(-20, slew: -1),
                () => sim.ResetForAircraftLoad(), () => { Pause(4); Send(0); Pause(0); }
            ];
            foreach (var stop in breaks)
            {
                for (int t = -8500; t < -20; t += 20) Send(t);
                stop();
                for (int t = 0; t <= 8100; t += 20) Send(t);
                feed.End();
                Require(clips.Count == 0, "订阅缺项、切机、移机或暂停时不拼接");
            }
            Pause(1);
            for (int t = -7000; t <= 8300; t += 20) Send(t);
            Pause(0);
            Require(clips.Count == 0 && logs.Count == 2 && logs.Count(x => x.Contains("不完整")) == 1, "暂停期间不记录，错误只提示一次");
            foreach (int ground in new[] { 1, -1 })
            {
                for (int t = -7000; t <= 8300; t += 20) Send(t, ground);
                var clip = clips.Last();
                var f = clip.Frames[clip.Touch];
                Require(f.Ground && f.IasKt == 135 && f.GroundKt == 142 && f.PitchUp == 3.4 &&
                    f.BankRight == -1.2 && clip.Frames[clip.Touch - 1].VerticalFpm == -360, "原生字段布局与单位");
                Require(f.Phone.Elevator == null && f.Phone.Brake == true &&
                    clip.Frames[clip.Touch + 1].Phone == default, "原生消息中的手机失效边界");
            }
            Require(clips.Count == 2 && events == 0, "复盘不能产生模拟器控制事件");

            // 同一个手机输入流交给两个完整输出实例，逐拍比较启用复盘前后的全部事件和遥测。
            var baseline = new List<(uint Id, uint Data)>();
            var observed = new List<(uint Id, uint Data)>();
            using var plain = new SimConnectOutput((id, value) => baseline.Add((id, value)), () => now);
            using var recording = new SimConnectOutput((id, value) => observed.Add((id, value)), () => now)
                { Landing = new LandingFeed(clips.Add, logs.Add, () => now) };
            for (int t = -12000; t <= 8200; t += 10)
            {
                now = 60000 + t;
                var state = State(3) with
                {
                    Seq = t + 12001, Elevator = (short)(25000 * Math.Sin(t / 450.0)),
                    Throttle = (short)Math.Clamp(-t * 5, -8000, 17000),
                    Buttons = (ushort)(t > 1300 ? 0x100 : 0)
                };
                if (t is < -5200 or > -4800) { plain.Apply(state); recording.ApplyControl(state, (byte)(t < 0 ? 2 : 1), t < 0 ? 1 : 2); }
                Put(0, size); Put(8, (int)SimConnectApi.RECV_ID_SIMOBJECT_DATA);
                Put(12, LandingFeed.Request); Put(20, LandingFeed.Request); Put(36, 10);
                var f = Frame(t);
                double[] values = [f.Ground ? 1 : 0, f.AglFt, f.VerticalFpm / 60, f.IasKt, f.GroundKt,
                    -f.PitchUp, -f.BankRight, f.LoadG, 0, f.AltitudeFt];
                Marshal.Copy(values, 0, ptr + 40, values.Length);
                recording.CheckDispatch(ptr, size);
                plain.TestTick();
                recording.TestTick();
                Require(baseline.SequenceEqual(observed) && plain.BuildTelemetry(t).Equals(recording.BuildTelemetry(t)),
                    $"启用复盘后输出差异 {t} ms");
                baseline.Clear();
                observed.Clear();
            }
            Require(clips.Count == 3 && clips[2].Frames.Any(f => f.Phone.Profile == null), "复盘与飞控并存，断流留空");
            Require(clips[2].Frames.Any(f => f.Phone is { Channel: 2, Generation: 1 }) &&
                clips[2].Frames.Any(f => f.Phone is { Channel: 1, Generation: 2 }) &&
                clips[2].Frames.Where(f => f.Phone.Profile == null).All(f => f.Phone.Seq == null),
                "着陆复盘跨路切换或断流记录错误");
        }
        finally { Marshal.FreeHGlobal(ptr); }
    }

    private static void Archive()
    {
        string path = Path.Combine(Path.GetTempPath(), $"AirYokeCheck-{Guid.NewGuid():N}");
        Directory.CreateDirectory(path);
        try
        {
            var logs = new List<string>();
            var sample = ExampleClip();
            using (var writer = new LandingArchive(logs.Add, path))
            {
                writer.Queue(sample); writer.Queue(sample);
            }
            string[] dirs = Directory.GetDirectories(path);
            Require(dirs.Length == 2 && logs.Count == 2, "同毫秒记录不覆盖，关闭时排空");
            foreach (var dir in dirs)
            {
                var doc = XDocument.Load(Path.Combine(dir, "landing.svg"));
                Require(doc.Descendants().All(x => x.Name.LocalName != "script") &&
                    !doc.ToString().Contains("NaN"), "离线图格式");
                string[] links = File.ReadAllLines(Path.Combine(dir, "link.csv"));
                Require(links.Length == sample.Frames.Length + 1 && links.All(row => row.Split(',').Length == 5) &&
                    links[sample.Touch + 1].StartsWith("0,"), "着陆通信数据未与样本对齐");
                string[] csv = File.ReadAllLines(Path.Combine(dir, "samples.csv"));
                Require(csv.Length == sample.Frames.Length + 1 && csv.All(row => row.Split(',').Length == 17) &&
                    csv[sample.Touch + 1].StartsWith("0,1,1,") &&
                    csv.Any(row => row.StartsWith("-9000,") && row.EndsWith(",,,,,,")), "CSV 时间与空白");
                Require(File.ReadAllText(Path.Combine(dir, "summary.txt")).Contains("第 2 次接地"), "简报");
            }
            string blocked = Path.Combine(path, "not-a-directory");
            File.WriteAllText(blocked, "keep");
            using (var fail = new LandingArchive(logs.Add, blocked)) fail.Queue(sample);
            Require(logs.Last().Contains("保存失败") && File.ReadAllText(blocked) == "keep", "写盘失败隔离");
        }
        finally { Directory.Delete(path, true); }
    }

    // 仅供自动验证与离线示例。不会打开任何通信端口，不会调用 SimConnect。
    private static LandingClip ExampleClip()
    {
        LandingClip? clip = null;
        var r = new LandingRecorder(c => clip = c);
        for (int t = -21000; t <= 8100; t += 20)
        {
            double s = t / 1000.0, approach = Math.Max(0, -s);
            double flare = Math.Clamp((s + 5) / 5, 0, 1);
            double bump = Math.Clamp((s - .32) / .86, 0, 1);
            double rollout = Math.Max(0, s - 1.18);
            double agl = 10 + 3 * approach + (approach < 5 ? .68 * approach * approach : 6.8 * (approach - 2.5)) +
                4 * bump * (1 - bump);
            double vertical = s < 0 ? -588 + 408 * flare + 20 * Math.Sin(s * 2) :
                bump is > 0 and < 1 ? 240 * (1 - 2 * bump) / .86 : 0;
            double pitch = 2.3 + 3.1 * flare - Math.Min(5.2, rollout * 1.4) + .21 * Math.Sin(s * 2);
            double ias = 136 + .6 * approach - Math.Max(0, s) * 4.3;
            double g = 1 + .02 * Math.Sin(s * 8) + .43 * Math.Exp(-s * s * 80) +
                .24 * Math.Exp(-rollout * rollout * 110) * (s < 1.18 ? 0 : 1);
            var p = new PhoneSample(2, 4 + 2.1 * Math.Sin(2 * s) + 18 * Math.Exp(-Math.Pow(s + 1.7, 2) / 4),
                -2, 0, 27 * (1 - Math.Clamp((s + 4) / 2, 0, 1)) - Math.Clamp((s - 2.2) * 50, 0, 65), s > 1.6);
            if (s is >= -9.5 and <= -8.5) p = default;
            r.Record(new(t + 30000, s >= 0 && (s < .32 || s >= 1.18), agl, agl + 130, vertical, ias,
                ias - 5, pitch, .8 * Math.Cos(s), g, p));
        }
        return clip! with { Time = new DateTimeOffset(2026, 12, 29, 12, 00, 00, TimeSpan.FromHours(8)) };
    }

    internal static int Example(string dir)
    {
        if (Directory.Exists(dir)) throw new IOException("请指定新的示例目录");
        Directory.CreateDirectory(dir);
        new LandingReport(ExampleClip(), true).WriteTo(dir);
        return 0;
    }

    internal static int Run()
    {
        Inputs();
        Boundaries();
        Dispatch();
        Archive();
        Sweep();
        Console.WriteLine("着陆复盘 · 手机时效、原生回包、暂停与切机、连续起落、文件回读和写盘故障隔离通过");
        return 0;
    }
}
