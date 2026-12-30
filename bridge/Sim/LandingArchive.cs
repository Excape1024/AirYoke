using System.Threading.Channels;

namespace AirYoke.Bridge.Sim;

/// <summary>消息泵只调用 TryWrite。单独的读端分析并落盘，目录完整后再发布。</summary>
internal sealed class LandingArchive : IDisposable
{
    private readonly Action<string> _log;
    private readonly Channel<LandingClip> _pending = Channel.CreateBounded<LandingClip>(
        new BoundedChannelOptions(3) { SingleReader = true, SingleWriter = true });
    private readonly Task _writer;

    internal LandingArchive(Action<string> log, string? root = null)
    {
        _log = log;
        _writer = Task.Run(async () =>
        {
            await foreach (var clip in _pending.Reader.ReadAllAsync())
            {
                try
                {
                    var path = root ?? Path.Combine(Environment.GetFolderPath(
                        Environment.SpecialFolder.LocalApplicationData), "AirYoke", "Landings");
                    var report = new LandingReport(clip);
                    string folder = Save(path, report);
                    _log($"{report.Headline} · 记录已保存至 %LOCALAPPDATA%\\AirYoke\\Landings\\{folder}");
                }
                catch (Exception e)
                {
                    _log($"着陆复盘保存失败（{e.GetType().Name}），请检查目录权限和可用空间。操纵不受影响。");
                }
            }
        });
    }

    internal void Queue(LandingClip clip)
    {
        if (!_pending.Writer.TryWrite(clip)) _log("着陆复盘写入繁忙，已跳过本次记录。");
    }

    private static string Save(string root, LandingReport report)
    {
        string suffix = Guid.NewGuid().ToString("N")[..10];
        string folder = $"{report.LocalTime:yyyyMMdd-HHmmss-fff}-{suffix}";
        string staging = Path.Combine(root, $".writing-{Guid.NewGuid():N}");
        Directory.CreateDirectory(staging);
        try
        {
            report.WriteTo(staging);
            Directory.Move(staging, Path.Combine(root, folder));
            return folder;
        }
        catch
        {
            try { Directory.Delete(staging, recursive: true); } catch (IOException) { }
            throw;
        }
    }

    public void Dispose()
    {
        _pending.Writer.TryComplete();
        // 释放模拟器之后再等写盘。磁盘阻塞时仍允许桌面应用退出。
        if (!_writer.Wait(TimeSpan.FromSeconds(3))) _log("着陆复盘仍在写入，退出时可能无法保存。");
    }
}
