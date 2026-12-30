using System.Globalization;
using System.Text;
using System.Threading.Channels;
using AirYoke.Bridge.Sim;

namespace AirYoke.Bridge.Link;

/// <summary>桥接本地故障记录。控制线程仅追加定长样本，分析与磁盘访问由单独的读端完成。</summary>
internal sealed class IncidentRecorder : IDisposable
{
    private const int Before = 30_000, After = 15_000, Interval = 20, MaxEvents = 64;
    private const long MaxBytes = 16L * 1024 * 1024;
    private const string Prefix = "AirYoke-Bridge-";
    private readonly record struct Frame(long At, string Channel, Protocol.State State, Protocol.Telemetry Telemetry,
        int Rtt, int Pending, long InputAge, long Rejected)
    {
        public bool Up => State.Session != 0 && InputAge <= Protocol.SessionLimitMs;
        public bool SimUp => (Telemetry.SystemFlags & 1) != 0;
        public bool Rearm => (Telemetry.SystemFlags & Protocol.SystemThrottleRearm) != 0;
        public bool Writing => (Telemetry.SystemFlags & Protocol.SystemThrottleWriting) != 0;
        public bool Active => Up && State.ThrottleEngaged && (State.Flags & (Protocol.FlagRelease | Protocol.FlagLinkProbe)) == 0;
    }
    private readonly record struct Mark(long At, string Reason);
    private sealed record Clip(DateTimeOffset Utc, Mark[] Events, int Extra, Frame[] Frames, bool Stopped)
    {
        internal long Start => Events[0].At;
    }

    private readonly object _sync = new();
    private readonly Frame[] _ring = new Frame[(Before + After) / Interval + 1];
    private readonly List<Mark> _events = new(MaxEvents);
    private readonly Channel<Clip> _queue = Channel.CreateBounded<Clip>(
        new BoundedChannelOptions(2) { SingleReader = true });
    private readonly Task _writer;
    private readonly Action<string> _log;
    private int _cursor, _count, _extra, _skipped;
    private bool _closed;
    private DateTimeOffset _utc;
    private Frame _previous;

    internal IncidentRecorder(Action<string> log, string? directory = null)
    {
        _log = log;
        _writer = Task.Run(async () =>
        {
            await foreach (var clip in _queue.Reader.ReadAllAsync().ConfigureAwait(false))
            {
                try
                {
                    var root = directory ?? Path.Combine(Environment.GetFolderPath(
                        Environment.SpecialFolder.LocalApplicationData), "AirYoke", "Incidents");
                    string name = Save(root, clip);
                    _log($"连接异常记录已保存到 %LOCALAPPDATA%\\AirYoke\\Incidents\\{name}.txt");
                    int skipped = Interlocked.Exchange(ref _skipped, 0);
                    if (skipped > 0) _log($"记录写入繁忙，已跳过 {skipped} 份报告。");
                }
                catch (Exception e)
                {
                    _log($"连接异常记录保存失败（{e.GetType().Name}），请检查目录权限及可用空间。");
                }
            }
        });
    }

    // 不将网络地址、蓝牙设备名或未经筛选的文本写入 CSV。
    private static string Label(string name) => name switch
    {
        "ADB" or "ADB 有线" or "ADB_REVERSE_TCP" => "ADB",
        "蓝牙" or "BLUETOOTH" => "BLUETOOTH",
        "USB 网络共享" or "USB_TETHER_UDP" => "USB_TETHER_UDP",
        _ => "NONE"
    };

    internal void Sample(long now, string channel, in Protocol.State state, in Protocol.Telemetry telemetry,
        int rttMs = -1, int pending = -1, long inputAgeMs = -1, long rejected = -1)
    {
        lock (_sync)
        {
            if (_closed || _count > 0 && now < _previous.At) return;
            if (_events.Count != 0 && now - _events[0].At > After) Finish(false);
            // 只保留是否存在会话。不要延长认证材料和真实会话标识的内存生命周期。
            var f = new Frame(now, Label(channel),
                state with { Session = state.Session == 0 ? 0 : 1, Proof = null },
                telemetry with { AckSession = telemetry.AckSession == 0 ? 0 : 1, Proof = null },
                rttMs, pending, inputAgeMs, rejected);
            if (_count != 0)
            {
                if (_previous.Up && !f.Up) Record(now, "有效输入中断，会话超时");
                if (_previous.Up && f.Up && _previous.Channel != f.Channel)
                    Record(now, $"操纵通道从 {_previous.Channel} 切换至 {f.Channel}");
                if (_previous.Up && _previous.SimUp && !f.SimUp) Record(now, "模拟器回读中断");
                if (!_previous.Rearm && f.Rearm && (_previous.Active || _previous.Writing))
                    Record(now, "桥接要求重新接管油门");
                // 无可靠到达时间不能判断超时。错过采样时不根据前后两帧猜测中间链路状况。
                if (_previous.Active && _previous.InputAge >= 0 && f.Active && inputAgeMs >= 0 &&
                    _previous.InputAge + _previous.State.ControlAgeMs <= Protocol.ControlLimitMs &&
                    inputAgeMs + state.ControlAgeMs > Protocol.ControlLimitMs)
                    Record(now, "油门输入超过 200 毫秒有效期");
            }
            // 边沿检测使用每次调用。黑匣子快照限到 50 Hz，热路径不格式化数据。
            _previous = f;
            if (_count == 0 || now - _ring[(_cursor + _ring.Length - 1) % _ring.Length].At >= Interval)
            {
                _ring[_cursor] = f;
                _cursor = (_cursor + 1) % _ring.Length;
                _count = Math.Min(_count + 1, _ring.Length);
            }
            if (_events.Count != 0 && now - _events[0].At >= After) Finish(false);
        }
    }

    // reason 只传应用定义的事件名，不传地址、路径、设备名或原始异常。
    internal void Trigger(long now, string reason)
    {
        lock (_sync)
        {
            if (_closed) return;
            now = Math.Max(now, _previous.At);
            if (_events.Count != 0 && now - _events[0].At > After) Finish(false);
            Record(now, reason);
        }
    }

    private void Record(long now, string reason)
    {
        if (_events.Count == 0) _utc = DateTimeOffset.UtcNow;
        if (_events.Count == MaxEvents) { _extra++; return; }
        if (reason.Length > 80) reason = reason[..80];
        _events.Add(new(now, reason.Replace('\r', ' ').Replace('\n', ' ')));
    }

    private void Finish(bool stopped)
    {
        long start = _events[0].At - Before;
        int first = (_cursor + _ring.Length - _count) % _ring.Length;
        int n = _count;
        while (n > 0 && _ring[first].At < start)
        {
            first = (first + 1) % _ring.Length;
            n--;
        }
        var frames = new Frame[n];
        int left = Math.Min(n, _ring.Length - first);
        Array.Copy(_ring, first, frames, 0, left);
        Array.Copy(_ring, 0, frames, left, n - left);
        if (!_queue.Writer.TryWrite(new(_utc, _events.ToArray(), _extra, frames, stopped)))
            Interlocked.Increment(ref _skipped);
        _events.Clear();
        _extra = 0;
    }

    private static string Save(string root, Clip clip)
    {
        Directory.CreateDirectory(root);
        string stem = Prefix + clip.Utc.ToString("yyyyMMdd-HHmmss-fff", CultureInfo.InvariantCulture)
            + "-" + Guid.NewGuid().ToString("N")[..8];
        string path = Path.Combine(root, stem);
        string csv = path + ".csv", txt = path + ".txt";
        bool published = false;
        try
        {
            using (var rows = new StreamWriter(new FileStream(csv + ".part", FileMode.CreateNew), Encoding.UTF8))
                WriteRows(rows, clip);
            using (var summary = new StreamWriter(new FileStream(txt + ".part", FileMode.CreateNew), Encoding.UTF8))
                WriteSummary(summary, clip);
            File.Move(csv + ".part", csv);
            published = true;
            File.Move(txt + ".part", txt);
        }
        catch
        {
            if (published) File.Delete(csv);
            File.Delete(csv + ".part");
            File.Delete(txt + ".part");
            throw;
        }
        Trim(root);
        return stem;
    }

    private static void WriteRows(StreamWriter rows, Clip clip)
    {
        rows.WriteLine("relative_ms,channel,seq,timestamp_ms,ack_seq,aircraft,flags,system_flags,engine_flags," +
            "input_age_ms,control_age_at_arrival_ms,sample_age_at_arrival_ms,rtt_ms,pending,rejected_total," +
            "elevator_pct,aileron_pct,rudder_pct,throttle_target_pct,brake,lever_left_pct,lever_right_pct," +
            "n1_left_pct,n1_right_pct,airspeed_kt,altitude_ft,vertical_speed_fpm,throttle_writing,rearm");
        foreach (var f in clip.Frames)
        {
            var s = f.State;
            var t = f.Telemetry;
            var input = PhoneSample.Read(s, f.InputAge);
            bool known = s.Session != 0;
            bool engine = f.SimUp && t.EngineAgeMs < 500 && (t.EngineFlags & 16) == 0;
            bool levers = engine && (t.EngineFlags & 1) != 0;
            bool n1 = engine && (t.EngineFlags & 2) != 0;
            static float? Valid(bool ok, float value) => ok && float.IsFinite(value) ? value : null;
            static long? Metric(long value) => value >= 0 ? value : null;
            rows.Write(FormattableString.Invariant($"{f.At - clip.Start},{f.Channel},{(known ? s.Seq : (int?)null)},{(known ? s.TimestampMs : (int?)null)},{(t.AckSession != 0 ? t.AckSeq : (int?)null)},{(known ? s.Aircraft : (byte?)null)},{s.Flags},{t.SystemFlags},{t.EngineFlags},"));
            rows.Write(FormattableString.Invariant($"{Metric(f.InputAge)},{(known ? s.ControlAgeMs : (ushort?)null)},{(known ? s.SampleAgeMs : (ushort?)null)},{Metric(f.Rtt)},{Metric(f.Pending)},{Metric(f.Rejected)},"));
            rows.Write(FormattableString.Invariant($"{input.Elevator:0.##},{input.Aileron:0.##},{input.Rudder:0.##},{input.Throttle:0.##},{input.Brake},{Valid(levers, t.ThrottlePos * 100):0.##},{Valid(levers, t.ThrottlePos2 * 100):0.##},"));
            rows.WriteLine(FormattableString.Invariant($"{Valid(n1, t.N1Left):0.##},{Valid(n1, t.N1Right):0.##},{Valid(f.SimUp, t.AirspeedKt):0.##},{Valid(f.SimUp, t.AltitudeFt):0.##},{Valid(f.SimUp, t.VerticalSpeedFpm):0.##},{f.Writing},{f.Rearm}"));
        }
    }

    private static void WriteSummary(StreamWriter report, Clip clip)
    {
        report.WriteLine("AirYoke · 桥接异常记录");
        report.WriteLine($"首次触发时间（UTC） {clip.Utc:O}");
        if (clip.Stopped) report.WriteLine("桥接提前退出，事后记录不完整。");
        if (clip.Frames.Length != 0)
        {
            var frames = clip.Frames;
            report.WriteLine($"采样区间 {frames[0].At - clip.Start} 至 {frames[^1].At - clip.Start} 毫秒，共 {frames.Length} 个样本。");
            long peak = frames.Max(f => f.InputAge);
            if (peak >= 0) report.WriteLine($"有效输入到达后最大间隔 {peak} 毫秒。");
            if (frames[0].Rejected >= 0 && frames[^1].Rejected >= frames[0].Rejected)
                report.WriteLine($"采样期间新增拒收 {frames[^1].Rejected - frames[0].Rejected} 帧。");
            report.WriteLine($"观测到的通道 {string.Join("、", frames.Select(f => f.Channel).Distinct())}");
        }
        else report.WriteLine("没有可用的输入样本。");
        report.WriteLine("事件时间相对首次触发，单位为毫秒。");
        foreach (var mark in clip.Events)
            report.WriteLine($"{mark.At - clip.Start,6}  {mark.Reason}");
        if (clip.Extra != 0) report.WriteLine($"另有 {clip.Extra} 个事件未逐条列出。");
        report.WriteLine("同名 CSV 中空值表示不可用。油门写入状态只代表桥接已提交事件，实际位置请看左右杆位回读。");
        report.WriteLine("跨端核对使用同次连接的 seq 与 timestamp_ms。设备时钟可能存在偏差，不能据此计算单向延迟。");
    }

    // 仅清理本程序生成且完整匹配命名规则的文件。保留其他目录、软链接及用户文件。
    private static void Trim(string root)
    {
        static bool Owned(FileInfo file)
        {
            if ((file.Attributes & FileAttributes.ReparsePoint) != 0 || file.Extension is not (".csv" or ".txt"))
                return false;
            string name = Path.GetFileNameWithoutExtension(file.Name);
            return name.StartsWith(Prefix, StringComparison.Ordinal) && name.Length == Prefix.Length + 28 &&
                name[^9] == '-' && uint.TryParse(name.AsSpan(name.Length - 8), NumberStyles.AllowHexSpecifier,
                    CultureInfo.InvariantCulture, out _) &&
                DateTime.TryParseExact(name.AsSpan(Prefix.Length, 19), "yyyyMMdd-HHmmss-fff",
                    CultureInfo.InvariantCulture, DateTimeStyles.None, out _);
        }
        int kept = 0;
        long total = 0;
        foreach (var pair in new DirectoryInfo(root).EnumerateFiles(Prefix + "*").Where(Owned)
            .GroupBy(f => Path.GetFileNameWithoutExtension(f.Name)).OrderByDescending(g => g.Max(f => f.LastWriteTimeUtc)))
        {
            long size = pair.Sum(f => f.Length);
            if (kept < 20 && total + size <= MaxBytes) { kept++; total += size; }
            else foreach (var file in pair) file.Delete();
        }
    }

    public void Dispose()
    {
        lock (_sync)
        {
            if (_closed) return;
            _closed = true;
            if (_events.Count != 0) Finish(true);
            _queue.Writer.TryComplete();
        }
        if (!_writer.Wait(TimeSpan.FromSeconds(2))) _log("连接异常记录仍在写入，退出时可能无法保存。");
    }
}
