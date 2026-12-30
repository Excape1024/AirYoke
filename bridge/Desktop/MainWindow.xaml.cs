using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Forms = System.Windows.Forms;

namespace AirYoke.Bridge.Desktop;

public partial class MainWindow : Window
{
    private DesktopSettings _settings = new();
    private BridgeRuntime? _runtime;
    private readonly DispatcherTimer _timer;
    private Forms.NotifyIcon? _tray;
    private bool _dryRun, _transition, _exiting, _closing;
    private readonly bool _smoke;
    private string _page = "overview";
    private string _logCache = "";

    public MainWindow(bool dryRun, bool smoke)
    {
        InitializeComponent(); _dryRun = dryRun; _smoke = smoke;
        if (!smoke)
        {
            try { _settings = DesktopSettings.Load(); }
            catch (Exception e) { ShowError($"无法读取设置，暂用默认值：{e.Message}"); }
        }
        LoadSettings();
        _timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(100) };
        _timer.Tick += (_, _) => Refresh();
        Loaded += async (_, _) =>
        {
            if (_smoke) return;
            CreateTray(); _timer.Start(); await StartRuntime();
        };
        Closed += (_, _) => { _timer.Stop(); _tray?.Dispose(); };
    }
    private void ShowError(string message) => System.Windows.MessageBox.Show(this, message, "AirYoke", MessageBoxButton.OK, MessageBoxImage.Warning);
    private void LoadSettings()
    {
        BluetoothEnabled.IsChecked = _settings.BluetoothEnabled;
        WiredEnabled.IsChecked = _settings.WiredEnabled;
        CloseAsk.IsChecked = _settings.CloseAction == CloseAction.Ask;
        CloseTray.IsChecked = _settings.CloseAction == CloseAction.Tray;
        CloseExit.IsChecked = _settings.CloseAction == CloseAction.Exit;
    }
    private bool SaveSettings()
    {
        if (_smoke) return true;
        try { _settings.Save(); return true; }
        catch (Exception e) { ShowError($"设置未保存：{e.Message}"); return false; }
    }
    private void CreateTray()
    {
        try
        {
            var menu = new Forms.ContextMenuStrip();
            menu.Items.Add("打开主窗口", null, (_, _) => Dispatcher.BeginInvoke(RestoreWindow));
            menu.Items.Add("退出程序", null, (_, _) => Dispatcher.BeginInvoke(async () => await ExitAsync()));
            _tray = new Forms.NotifyIcon { Icon = System.Drawing.SystemIcons.Application, Text = "AirYoke · 等待连接", ContextMenuStrip = menu, Visible = true };
            _tray.DoubleClick += (_, _) => Dispatcher.BeginInvoke(RestoreWindow);
            _tray.BalloonTipClicked += (_, _) => Dispatcher.BeginInvoke(RestoreWindow);
        }
        catch (Exception e) { _tray?.Dispose(); _tray = null; ShowError($"无法创建托盘图标，窗口将保持可见：{e.Message}"); }
    }
    public void RestoreWindow() { Show(); WindowState = WindowState.Normal; Activate(); }
    private bool HideToTray()
    {
        if (_tray == null || !_tray.Visible) { ShowError("托盘图标不可用，已保留主窗口。请修复任务栏后重试，或选择退出程序。"); return false; }
        Hide();
        if (!_settings.TrayHintShown)
        {
            _tray.ShowBalloonTip(4000, "AirYoke 正在后台运行", "手机连接与操纵继续运行。双击托盘图标恢复窗口。", Forms.ToolTipIcon.Info);
            _settings.TrayHintShown = true; SaveSettings();
        }
        return true;
    }
    private async void WindowClosing(object? sender, CancelEventArgs e)
    {
        if (_exiting) return;
        e.Cancel = true;
        if (_closing) return;
        _closing = true;
        try
        {
            var choice = _settings.CloseAction;
            if (choice == CloseAction.Ask)
            {
                var dialog = new CloseChoiceWindow { Owner = this };
                if (dialog.ShowDialog() != true) return;
                choice = dialog.Choice;
                if (dialog.RememberChoice) { _settings.CloseAction = choice; SaveSettings(); LoadSettings(); }
            }
            if (choice == CloseAction.Tray) HideToTray();
            else
            {
                // 先退出 Closing 回调，再真正关闭，避免同步完成时重入 WPF 关闭流程。
                await Dispatcher.Yield(DispatcherPriority.Background);
                await ExitAsync();
            }
        }
        finally { _closing = false; }
    }
    private async Task ExitAsync()
    {
        if (_exiting) return;
        if (_transition) { RestoreWindow(); ShowError("连接正在切换，请稍候再退出。"); return; }
        _transition = true; ConnectButton.IsEnabled = false; HeroStatus.Text = "正在释放操纵并退出";
        try
        {
            var runtime = _runtime; _runtime = null;
            if (runtime != null) await runtime.DisposeAsync();
            _timer.Stop(); _tray?.Dispose(); _tray = null;
            _exiting = true; Close(); System.Windows.Application.Current.Shutdown();
        }
        catch (Exception e) { RestoreWindow(); ShowError($"退出未完成：{e.Message}"); }
        finally { _transition = false; ConnectButton.IsEnabled = true; }
    }
    private async Task StartRuntime()
    {
        if (_transition) return;
        _transition = true; ConnectButton.IsEnabled = false;
        try
        {
            var old = _runtime; _runtime = null;
            if (old != null) await old.DisposeAsync();
            _runtime = new BridgeRuntime(_dryRun, _settings.BluetoothEnabled, _settings.WiredEnabled);
            _runtime.Start(); Refresh();
        }
        catch (Exception e) { ShowError($"连接启动失败：{e.Message}"); }
        finally { _transition = false; ConnectButton.IsEnabled = true; }
    }
    private async void ConnectClick(object sender, RoutedEventArgs e)
    {
        if (_transition) return;
        if (_runtime == null) { await StartRuntime(); return; }
        _transition = true; ConnectButton.IsEnabled = false;
        try { var old = _runtime; _runtime = null; await old.DisposeAsync(); Refresh(); }
        catch (Exception ex) { ShowError($"停止连接失败：{ex.Message}"); }
        finally { _transition = false; ConnectButton.IsEnabled = true; }
    }
    private void ShowPage(string page)
    {
        _page = page;
        OverviewPage.Visibility = page == "overview" ? Visibility.Visible : Visibility.Collapsed;
        SettingsPage.Visibility = page == "settings" ? Visibility.Visible : Visibility.Collapsed;
        DiagnosticsPage.Visibility = page == "diagnostics" ? Visibility.Visible : Visibility.Collapsed;
        OverviewNav.Background = Brush(page == "overview" ? "#294363" : "#101925");
        SettingsNav.Background = Brush(page == "settings" ? "#294363" : "#101925");
        DiagnosticsNav.Background = Brush(page == "diagnostics" ? "#294363" : "#101925");
        PageTitle.Text = page == "overview" ? "连接总览" : page == "settings" ? "连接与设置" : "诊断与记录";
        PageSubtitle.Text = page == "overview" ? "连接手机，准备你的下一次飞行。" : page == "settings" ? "按你的习惯，设置连接与窗口行为。" : "看清连接状态，定位实际问题。";
        Refresh();
    }
    private static SolidColorBrush Brush(string color) { var result = new SolidColorBrush((Color)ColorConverter.ConvertFromString(color)); result.Freeze(); return result; }
    private void OverviewClick(object sender, RoutedEventArgs e) => ShowPage("overview");
    private void SettingsClick(object sender, RoutedEventArgs e) => ShowPage("settings");
    private void DiagnosticsClick(object sender, RoutedEventArgs e) => ShowPage("diagnostics");
    private async void SaveSettingsClick(object sender, RoutedEventArgs e)
    {
        bool bluetooth = BluetoothEnabled.IsChecked == true, wired = WiredEnabled.IsChecked == true;
        if (!bluetooth && !wired) { ShowError("至少保留一种连接方式；如需暂停桥接，请在总览点击停止连接。"); return; }
        bool changed = bluetooth != _settings.BluetoothEnabled || wired != _settings.WiredEnabled;
        if (changed && _runtime != null && System.Windows.MessageBox.Show(this,
            "更改连接方式会释放操纵并重启连接。是否现在应用？", "应用连接设置", MessageBoxButton.OKCancel, MessageBoxImage.Question) != MessageBoxResult.OK) return;
        _settings.BluetoothEnabled = bluetooth; _settings.WiredEnabled = wired;
        _settings.CloseAction = CloseTray.IsChecked == true ? CloseAction.Tray : CloseExit.IsChecked == true ? CloseAction.Exit : CloseAction.Ask;
        if (!SaveSettings()) return;
        SaveHint.Text = "已保存";
        if (changed && _runtime != null) await StartRuntime();
    }
    private void BluetoothSettingsClick(object sender, RoutedEventArgs e)
    {
        try { Process.Start(new ProcessStartInfo("ms-settings:bluetooth") { UseShellExecute = true }); }
        catch (Exception ex) { ShowError($"无法打开系统蓝牙设置：{ex.Message}"); }
    }
    private async void DryRunClick(object sender, RoutedEventArgs e)
    {
        if (_transition) return;
        string prompt = _dryRun ? "切换为正式桥接后，手机输入可能操纵飞机。请确认模拟器处于地面测试状态。" : "切换为空转会释放当前操纵，并停止向模拟器发送输入。";
        if (System.Windows.MessageBox.Show(this, prompt, "切换运行模式", MessageBoxButton.OKCancel, MessageBoxImage.Question) != MessageBoxResult.OK) return;
        _dryRun = !_dryRun; await StartRuntime();
    }
    private void ExportClick(object sender, RoutedEventArgs e)
    {
        var dialog = new Microsoft.Win32.SaveFileDialog { FileName = $"AirYoke-诊断-{DateTime.Now:yyyyMMdd-HHmmss}.txt", Filter = "文本文件|*.txt" };
        if (dialog.ShowDialog(this) != true) return;
        try { File.WriteAllText(dialog.FileName, $"AirYoke 4.0 RC2\n{Metrics.Text}\n\n{_logCache}\n\n端到端延迟与真机验收：未由本记录证明。"); }
        catch (Exception ex) { ShowError($"导出失败：{ex.Message}"); }
    }
    private void Refresh()
    {
        var s = _runtime?.Snapshot;
        if (_tray != null) _tray.Text = "AirYoke · " + (s?.LinkUp == true ? s.Channel + "已连接" : "等待连接");
        if (_transition || !IsVisible && !_smoke) return;
        ConnectButton.Content = _runtime == null ? "启动连接" : "停止连接";
        ModeBadge.Text = _dryRun ? "空转诊断" : "本地连接";
        HeroStatus.Text = s?.Status ?? "连接已停止";
        HeroDetail.Text = s?.LinkUp == true ? s.SimUp ? "手机与模拟器已连接。请在手机上校准，并按需接管操纵。" : "手机链路已就绪；等待有效模拟器反馈后才能接管油门。"
            : "启动桥接后，在手机连接页选择已配对电脑；也可以使用 USB 有线连接。";
        PhoneStatus.Text = s?.LinkUp == true ? s.Channel : "等待手机";
        PhoneDetail.Text = s?.LinkUp == true ? "手机会话已确认" : "蓝牙配对后，在手机中选择电脑";
        SimStatus.Text = _dryRun ? "空转 · 不操纵" : s?.SimUp == true ? "模拟器已连接" : "等待 MSFS";
        SimDetail.Text = s?.SimUp == true ? s.Telemetry.Aircraft == 1 ? "iniBuilds A320neo V2" : s.Telemetry.Aircraft == 2 ? "FlyByWire A32NX" : s.Telemetry.Aircraft == 3 ? "通用 · 标准机型控制" :
            s.Telemetry.Aircraft == 4 ? ((s.Telemetry.EngineFlags & 16) != 0 ? "F/A-18E · 请核对机模" : "MSFS · F/A-18E") : "等待机模识别" : "进入支持的机模后自动连接";
        bool yoke = s?.LinkUp == true && s.State.Calibrated &&
            (s.State.Flags & Protocol.FlagYokeEnabled) != 0 && s.State.SampleAgeMs + s.InputAge <= Protocol.SampleLimitMs &&
            s.State.ControlAgeMs + s.InputAge <= Protocol.ControlLimitMs;
        bool throttle = s?.LinkUp == true && s.SimUp &&
            (s.Telemetry.SystemFlags & Protocol.SystemThrottleWriting) != 0;
        bool blocked = s?.LinkUp == true && (s.Telemetry.SystemFlags & Protocol.SystemThrottleRearm) != 0;
        bool feedback = s?.LinkUp == true && s.SimUp && (s.Telemetry.EngineFlags & 1) != 0 && s.Telemetry.EngineAgeMs < 500;
        YokeLabel.Text = yoke ? "体感 · 已启用" : "体感 · 未启用";
        ThrottleLabel.Text = throttle ? "推力 · 正在写入" : blocked ? "推力 · 等待交还" : "推力 · 未写入";
        FeedbackLabel.Text = s?.State.Aircraft == 3 ? "油门 · 不同步" : feedback ? "反馈 · 有效" : "反馈 · 等待";
        YokeMeter.Value = yoke ? Math.Max(Math.Abs(s!.State.AileronNorm), Math.Abs(s.State.ElevatorNorm)) * 100 : 0;
        ThrottleMeter.Value = throttle ? Math.Abs(s!.State.ThrottleNorm) * 100 : 0;
        FeedbackMeter.Value = feedback ? 100 : 0;
        BluetoothStatus.Text = s?.Bluetooth ?? "监听未启动";
        DryRunButton.Content = _dryRun ? "切换为正式桥接" : "切换为空转诊断";
        if (_page == "diagnostics")
        {
            Metrics.Text = s == null ? "连接未启动" : $"当前通道：{s.Channel}    接收速率：{s.Rate:F0} 帧/秒\n有效消息：{s.Received}    拒收消息：{s.Rejected}\n最近有效输入：{(s.InputAge < 0 ? "尚无输入" : s.InputAge + " 毫秒前")}\n反馈源数据年龄：{(s.Telemetry.EngineAgeMs == ushort.MaxValue || !feedback ? "无有效反馈" : s.Telemetry.EngineAgeMs + " 毫秒")}";
            if (s?.LinkUp == true)
            {
                string mode = s.State.TouchRudder ? "手指拖动" : s.State.Calibrated ? "已校准" : "待触控";
                Metrics.Text += $"\n手机输入：{s.State.RudderNorm:P0}  {mode}";
                if (!s.DryRun && s.SimUp) Metrics.Text += $"\n{_runtime?.TouchReadback}";
            }
            if (s?.LinkUp == true && s.State.Aircraft == 2 && s.SimUp && !s.DryRun)
            {
                var t = s.Telemetry;
                bool supported = t.Aircraft == 2 && (t.SystemFlags & Protocol.SystemFbwHandles) != 0 &&
                    (t.EngineFlags & 16) == 0;
                string flap = supported && t.FlapsCount == 5 ? t.FlapsIndex.ToString() : "—";
                string parking = supported && (t.EngineFlags & Protocol.FbwParkingValid) != 0
                    ? ((t.SystemFlags & 4) != 0 ? "开" : "关") : "—";
                Metrics.Text += $"\nA32NX 座舱手柄    襟翼 {flap}    驻车 {parking}";
            }
            if (s?.LinkUp == true && s.State.Aircraft == 4)
            {
                static string Value(float x) => float.IsFinite(x) ? x.ToString("0.0") : "—";
                var t = s.Telemetry;
                Metrics.Text += $"\n横杆 {s.State.RudderNorm:P0}  前轮目标 {s.State.Steering / Protocol.AxisMax:P0}  输入 {Value(t.SteerInput * 100)}%  限制 {Value(t.SteerLimit)}°  实际 {Value(t.WheelAngle)}°";
            }
            string logs = string.Join(Environment.NewLine, _runtime?.Logs ?? []);
            if (logs != _logCache) { _logCache = logs; LogText.Text = logs; }
        }
    }
    internal async Task CaptureSmokeAsync(string path)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(path))!);
        foreach (string page in new[] { "overview", "settings", "diagnostics" })
        {
            ShowPage(page); UpdateLayout(); await Dispatcher.Yield(DispatcherPriority.ApplicationIdle);
            var content = (FrameworkElement)Content;
            var bitmap = new RenderTargetBitmap((int)content.ActualWidth, (int)content.ActualHeight, 96, 96, PixelFormats.Pbgra32);
            bitmap.Render(content);
            var encoder = new PngBitmapEncoder(); encoder.Frames.Add(BitmapFrame.Create(bitmap));
            string target = Path.Combine(Path.GetDirectoryName(path)!, Path.GetFileNameWithoutExtension(path) + "-" + page + ".png");
            using var output = File.Create(target); encoder.Save(output);
        }
        // 直接走实际关闭处理器，验证隐藏不会终止窗口，再走恢复与退出。
        CreateTray();
        _settings.TrayHintShown = true;
        _settings.CloseAction = CloseAction.Tray;
        Close();
        if (IsVisible || _exiting) throw new InvalidOperationException("关闭到托盘行为错误");
        RestoreWindow();
        if (!IsVisible) throw new InvalidOperationException("托盘恢复窗口失败");
        Console.WriteLine("桌面检查：三页渲染、关闭隐藏、恢复窗口通过");
        _settings.CloseAction = CloseAction.Exit;
        Close();
    }
}
