using System.Text;
using static System.FormattableString;

namespace AirYoke.Bridge.Sim;

/// <summary>离线分析。时间来自电脑收到游戏帧的单调时钟，不推算网络延迟。</summary>
internal sealed partial class LandingReport
{
    private LandingClip Clip { get; }
    internal DateTimeOffset LocalTime { get; }
    private LandingFrame[] Frames => Clip.Frames;
    private LandingFrame Ground => Frames[Clip.Touch];
    private LandingFrame LastAir => Frames[Clip.Touch - 1];
    private int Last => Frames.Length - 1;
    private long Offset(int i) => Clip.Offset(i);
    private long LeadMs => Ground.Ms - LastAir.Ms;
    private readonly bool _example;
    internal readonly List<int> Contacts = [];
    internal double PeakG { get; }
    private string Condition => Clip.Interrupted ? "记录提前结束" :
        !Frames[Last].Ground && Frames[Last].AglFt > Ground.AglFt + 20 ? "已再次离地" : "记录完成";
    private string ProfileLabel => Ground.Phone.Profile.HasValue ? $"手机模式    {Profile}" : $"接地时手机数据缺失    上次模式 {Profile}";
    private string Profile => Frames.Take(Clip.Touch + 1).Last(f => f.Phone.Profile.HasValue).Phone.Profile switch
    {
        AircraftProfile.IniBuilds => "iniBuilds A320neo V2",
        AircraftProfile.FlyByWire => "FlyByWire A32NX",
        AircraftProfile.Generic => "通用固定翼",
        AircraftProfile.F18 => "F/A-18E",
        _ => "A320neo"
    };

    internal string Headline => Invariant($"着陆复盘 · 接地前 {LeadMs} ms 垂直速度 {LastAir.VerticalFpm:0} ft/min · {Contacts.Count} 次接地 · {Condition}");

    internal LandingReport(LandingClip clip, bool example = false)
    {
        Clip = clip;
        LocalTime = example ? clip.Time : clip.Time.ToLocalTime();
        _example = example;
        Contacts.Add(clip.Touch);
        int air = -1, candidate = -1;
        PeakG = Ground.LoadG;
        for (int i = clip.Touch + 1; i < Frames.Length; i++)
        {
            var f = Frames[i];
            if (Offset(i) <= 1000) PeakG = Math.Max(PeakG, f.LoadG);
            if (!f.Ground)
            {
                if (air < 0 || candidate >= 0) air = i;
                candidate = -1;
            }
            else if (air >= 0)
            {
                if (candidate < 0)
                {
                    if (f.Ms - Frames[air].Ms < 150) { air = -1; continue; }
                    candidate = i;
                }
                if (f.Ms - Frames[candidate].Ms >= LandingRecorder.ConfirmMs)
                {
                    Contacts.Add(candidate);
                    air = candidate = -1;
                }
            }
        }
    }

    internal void WriteTo(string dir)
    {
        var utf8 = new UTF8Encoding(true);
        using (var csv = new StreamWriter(Path.Combine(dir, "samples.csv"), false, utf8))
        {
            csv.WriteLine("offset_ms,on_ground,contact_no,agl_ft,altitude_ft,vertical_fpm,ias_kt,ground_kt,pitch_up_deg,bank_right_deg,load_g,phone_profile,elevator_pct,aileron_pct,rudder_pct,throttle_pct,brake");
            int contact = 0;
            for (int i = 0; i < Frames.Length; i++)
            {
                var f = Frames[i];
                var p = f.Phone;
                int? number = contact < Contacts.Count && Contacts[contact] == i ? ++contact : null;
                int? brake = p.Brake.HasValue ? (p.Brake.Value ? 1 : 0) : null;
                csv.WriteLine(Invariant($"{Offset(i)},{(f.Ground ? 1 : 0)},{number},{f.AglFt:0.###},{f.AltitudeFt:0.###},{f.VerticalFpm:0.###},{f.IasKt:0.###},{f.GroundKt:0.###},{f.PitchUp:0.###},{f.BankRight:0.###},{f.LoadG:0.####},{p.Profile},{p.Elevator:0.###},{p.Aileron:0.###},{p.Rudder:0.###},{p.Throttle:0.###},{brake}"));
            }
        }
        // 单独写通信记录，保留既有 samples.csv 的列及顺序。
        using (var link = new StreamWriter(Path.Combine(dir, "link.csv"), false, utf8))
        {
            link.WriteLine("offset_ms,channel,generation,seq,control_age_ms");
            for (int i = 0; i < Frames.Length; i++)
            {
                var p = Frames[i].Phone;
                string channel = p.Channel switch { 1 => "BLUETOOTH", 2 => "ADB", 3 => "USB_TETHER_UDP", _ => "" };
                int? generation = p.Channel == 0 ? null : p.Generation;
                link.WriteLine(Invariant($"{Offset(i)},{channel},{generation},{p.Seq},{p.Age}"));
            }
        }
        File.WriteAllText(Path.Combine(dir, "summary.txt"), Summary(), utf8);
        File.WriteAllText(Path.Combine(dir, "landing.svg"), Chart());
    }

    private string FirstAfterTouch(Func<PhoneSample, bool> condition)
    {
        for (int i = Clip.Touch; i <= Last; i++)
            if (condition(Frames[i].Phone))
                return i == Clip.Touch ? "接地时已有" : Invariant($"+{Offset(i) / 1000.0:0.00} s");
        return "未观测到";
    }

    private string Summary()
    {
        var text = new StringBuilder();
        void Line(FormattableString value) => text.AppendLine(Invariant(value));
        if (_example) text.AppendLine("合成示例数据，仅供阅读演示。");
        Line($"AirYoke 4.0    {LocalTime:yyyy-MM-dd HH:mm:ss zzz}    {ProfileLabel}");
        text.AppendLine(Headline);
        Line($"片段 {Offset(0) / 1000.0:0.00} 至 +{Offset(Last) / 1000.0:0.00} 秒，共 {Frames.Length} 帧。");
        Line($"首次接地后 {Math.Min(1000, Offset(Last)) / 1000.0:0.00} 秒内的采样过载峰值为 {PeakG:0.00} g。");
        Line($"接地起首次观测到的手机目标    刹车 {FirstAfterTouch(p => p.Brake == true)}    反推 {FirstAfterTouch(p => p.Throttle < 0)}");
        text.AppendLine();
        for (int n = 0; n < Contacts.Count; n++)
        {
            int i = Contacts[n];
            var prior = Frames[i - 1];
            var f = Frames[i];
            Line($"第 {n + 1} 次接地    +{Offset(i) / 1000.0:0.000} s    指示空速 {f.IasKt:0.0} kt    地速 {f.GroundKt:0.0} kt");
            Line($"接地前 {f.Ms - prior.Ms} ms 垂直速度 {prior.VerticalFpm:0} ft/min    接地俯仰 {f.PitchUp:0.0}°    坡度 {f.BankRight:0.0}°");
        }

        text.AppendLine("\n进近对照    时间 / 离地高度 / 垂直速度 / 俯仰 / 手机升降舵目标");
        foreach (int seconds in new[] { 10, 5, 3, 2, 1, 0 })
        {
            int i = Clip.Touch - 1;
            while (i >= 0 && Offset(i) > -seconds * 1000) i--;
            if (i < 0) continue;
            var f = Frames[i];
            string value = f.Phone.Elevator.HasValue ? Invariant($"{f.Phone.Elevator:0.0}%") : "—";
            Line($"{Offset(i) / 1000.0,7:0.000} s    {f.AglFt,6:0.0} ft    {f.VerticalFpm,6:0} ft/min    {f.PitchUp,5:0.0}°    {value}");
        }
        text.AppendLine("\n电脑收到首次持续接地的第一帧时记为零秒。离地满 150 ms 并重新连续着地至少 40 ms 才计入下一次接地。");
        text.AppendLine("垂直速度取上一空中样本，下降为负，不能用作轮胎冲击速度。过载峰值受游戏帧率影响。");
        text.AppendLine("俯仰以抬头为正，坡度以右倾为正。空白代表未接管、失效或缺少数据。手机目标不代表机模执行。");
        return text.ToString();
    }
}
