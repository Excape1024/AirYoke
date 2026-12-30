using System.Globalization;
using System.Security;
using System.Text;
using static System.FormattableString;

namespace AirYoke.Bridge.Sim;

// 独立矢量图，无脚本、无网络依赖。每条曲线共享同一时间轴，缺失值处断开。
internal sealed partial class LandingReport
{
    private string Chart()
    {
        const string ink = "#122e3d", grey = "#486373", teal = "#007d75", orange = "#bc4519";
        const int left = 222, right = 1210, top = 286, row = 113, bottom = top + row * 7;
        var svg = new StringBuilder();
        void Add(FormattableString s) => svg.AppendLine(Invariant(s));
        void Text(double x, double y, string msg, int size = 16, string color = ink, int weight = 400, string anchor = "start") =>
            Add($"<text x='{x:0.0}' y='{y:0.0}' fill='{color}' font-size='{size}' font-weight='{weight}' text-anchor='{anchor}'>{SecurityElement.Escape(msg)}</text>");
        void Line(double x, double y, double x2, double y2, string color, double width = 1) =>
            Add($"<path d='M{x:0.0} {y:0.0} L{x2:0.0} {y2:0.0}' fill='none' stroke='{color}' stroke-width='{width}'/>");

        Add($"<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 1260 1210' width='1260' height='1210' font-family='Segoe UI, Microsoft YaHei, Noto Sans CJK SC, sans-serif'>");
        Add($"<title>AirYoke · 着陆复盘</title><rect width='1260' height='1210' fill='white'/>");
        Add($"<rect width='1260' height='8' fill='{teal}'/>");
        Text(50, 54, "AIRYOKE   /   04", 20, teal, 700);
        Text(246, 54, "着陆复盘", 25, ink, 700);
        Text(425, 54, ProfileLabel, 17, grey);
        Text(right, 54, Invariant($"{LocalTime:yyyy.MM.dd   HH:mm:ss   zzz}"), 17, grey, 500, "end");
        Line(50, 81, right, 81, "#b9ccce");

        void Metric(int x, string label, string value, string note)
        {
            Text(x, 117, label, 17, grey);
            Text(x, 163, value, 33, ink, 700);
            Text(x, 196, note, 16, grey);
        }
        Metric(50, "接地前垂直速度", Invariant($"{LastAir.VerticalFpm:0} ft/min"), $"最后空中样本 · 提前 {LeadMs} ms");
        Metric(369, "首次接地空速", Invariant($"{Ground.IasKt:0.0} kt"), Invariant($"地速 {Ground.GroundKt:0.0} kt"));
        Metric(654, "接地俯仰", Invariant($"{Ground.PitchUp:0.0}°"), Invariant($"坡度 {Ground.BankRight:0.0}°"));
        Metric(932, "采样过载峰值", Invariant($"{PeakG:0.00} g"), Invariant($"首次接地后 {Math.Min(1000, Offset(Last)) / 1000.0:0.00} s 内"));

        Text(50, 251, $"{Contacts.Count} 次接地", 21, orange, 700);
        Text(222, 251, Condition, 17, Clip.Interrupted ? orange : grey);
        Text(415, 251, $"刹车目标   {FirstAfterTouch(p => p.Brake == true)}", 17, grey);
        Text(690, 251, $"反推目标   {FirstAfterTouch(p => p.Throttle < 0)}", 17, grey);
        Text(right, 251, _example ? "合成数据示例" : "时间以首次接地为零点", 17, _example ? orange : grey, 600, "end");

        // 给零点两侧留足空间，中断片段也不把末帧延长到窗口右边缘。
        int start = (int)Math.Floor(Offset(0) / 2000.0) * 2;
        int end = Math.Max(2, (int)Math.Ceiling(Offset(Last) / 1000.0));
        double X(double second) => left + (second - start) / (end - start) * (right - left);
        double At(int i) => X(Offset(i) / 1000.0);
        Add($"<rect x='{X(0):0.0}' y='{top}' width='{At(Last) - X(0):0.0}' height='{bottom - top}' fill='#f1f7f6'/>");
        for (int tick = start; tick <= end; tick += 2)
        {
            Line(X(tick), top, X(tick), bottom, "#dce6e6");
            Text(X(tick), bottom + 30, tick == 0 ? "0 s" : tick.ToString("+0;-0", CultureInfo.InvariantCulture),
                15, tick == 0 ? orange : grey, tick == 0 ? 700 : 400, "middle");
        }

        void Trace(int index, string title, string unit, string color, Func<LandingFrame, double?> select,
            double min, double max, double step)
        {
            int y = top + row * index;
            Text(50, y + 49, title, 18, ink, 600);
            Text(50, y + 76, unit, 15, grey);
            Line(50, y, right, y, "#c8d8dc");
            bool any = false;
            foreach (var f in Frames)
            {
                if (select(f) is not double v) continue;
                any = true;
                min = Math.Min(min, Math.Floor(v / step) * step);
                max = Math.Max(max, Math.Ceiling(v / step) * step);
            }
            if (!any) { Text(left + 18, y + 63, "无有效手机目标", 16, grey); return; }
            double Y(double v) => y + 12 + (max - v) / (max - min) * (row - 24);
            void Label(double v) => Text(left - 13, Y(v) + 5, Invariant($"{v:0.#}"), 14, grey, 400, "end");
            Label(max);
            Label(min);
            double reference = index == 4 ? 1 : 0;
            if (reference > min && reference < max)
            {
                Line(left, Y(reference), right, Y(reference), "#a7bdc3");
                if (Math.Min(Y(reference) - Y(max), Y(min) - Y(reference)) >= 17) Label(reference);
            }

            var path = new StringBuilder();
            bool pen = false;
            for (int i = 0; i <= Last; i++)
            {
                if (select(Frames[i]) is not double v) { pen = false; continue; }
                path.Append(CultureInfo.InvariantCulture, $"{(pen ? 'L' : 'M')}{At(i):0.0} {Y(v):0.0}");
                pen = true;
            }
            Add($"<path d='{path}' fill='none' stroke='{color}' stroke-width='2.5' stroke-linejoin='round' stroke-linecap='round'/>");
            int marker = index == 1 ? Clip.Touch - 1 : Clip.Touch;
            if (select(Frames[marker]) is double value)
                Add($"<circle cx='{At(marker):0.0}' cy='{Y(value):0.0}' r='4.4' fill='{color}' stroke='white' stroke-width='1.5'/>");
        }

        foreach (int i in Contacts)
            Line(At(i), top, At(i), bottom, i == Clip.Touch ? orange : "#e99b72", 2);
        Trace(0, "离地高度", "ft", teal, f => f.AglFt, 0, 50, 50);
        Trace(1, "垂直速度", "ft/min", teal, f => f.VerticalFpm, -300, 100, 100);
        Trace(2, "指示空速", "kt", teal, f => f.IasKt, Math.Floor(Ground.IasKt / 10) * 10 - 10, Math.Ceiling(Ground.IasKt / 10) * 10 + 10, 10);
        Trace(3, "俯仰", "°  抬头为正", teal, f => f.PitchUp, -2, 6, 2);
        Trace(4, "过载", "g", teal, f => f.LoadG, .8, 1.2, .2);
        Trace(5, "手机升降舵", "%  拉杆为正", "#3659ad", f => f.Phone.Elevator, -20, 20, 10);
        Trace(6, "手机油门", "%  反推为负", "#3659ad", f => f.Phone.Throttle, -20, 20, 10);
        Line(50, bottom, right, bottom, "#c8d8dc");
        Text(50, bottom + 30, "相对时间 / 秒", 15, grey);
        Text(50, 1155, "橙线标记每次确认的接地。垂直速度取接地前最后一帧，不代表轮胎冲击速度。", 16, grey);
        Text(50, 1183, "蓝线为手机目标，空白表示未接管或数据不可用。横轴使用电脑接收时间，过载峰值受采样频率影响。", 16, grey);
        return svg.AppendLine("</svg>").ToString();
    }
}
