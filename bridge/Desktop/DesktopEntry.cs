using System.IO;
using System.Windows;

namespace AirYoke.Bridge.Desktop;

public static class DesktopEntry
{
    [STAThread]
    public static int Main(string[] args)
    {
        bool smoke = args.Contains("--ui-smoke");
        if (args.Length > 0 && !smoke && !args.Contains("--dry-run"))
            return Program.Main(args).GetAwaiter().GetResult();
        using var mutex = new Mutex(true, "Local\\AirYoke.Desktop.v2", out bool first);
        using var show = new EventWaitHandle(false, EventResetMode.AutoReset, "Local\\AirYoke.Desktop.Show.v2");
        if (!first && !smoke) { show.Set(); return 0; }
        try
        {
            var app = new System.Windows.Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
            var window = new MainWindow(args.Contains("--dry-run"), smoke);
            app.MainWindow = window;
            var wait = ThreadPool.RegisterWaitForSingleObject(show, (_, _) =>
                app.Dispatcher.BeginInvoke(window.RestoreWindow), null, Timeout.Infinite, false);
            if (smoke)
            {
                int index = Array.IndexOf(args, "--ui-smoke");
                var path = index + 1 < args.Length ? args[index + 1] : Path.Combine(AppContext.BaseDirectory, "界面预览.png");
                window.Loaded += (_, _) => window.Dispatcher.BeginInvoke(async () =>
                {
                    try { await window.CaptureSmokeAsync(path); }
                    catch (Exception e) { Console.Error.WriteLine(e); app.Shutdown(1); }
                }, System.Windows.Threading.DispatcherPriority.ApplicationIdle);
            }
            window.Show();
            int result = app.Run(); wait.Unregister(null); return result;
        }
        catch (Exception e)
        {
            if (smoke) Console.Error.WriteLine(e);
            else System.Windows.MessageBox.Show($"程序未能启动：{e.Message}", "AirYoke", MessageBoxButton.OK, MessageBoxImage.Error);
            return 1;
        }
        finally { if (first) mutex.ReleaseMutex(); }
    }
}
