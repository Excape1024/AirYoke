using System.Diagnostics;
using System.Globalization;

namespace AirYoke.Bridge.Link;

/// <summary>
/// 仅对 adb 已识别、已授权的唯一设备维护反向映射。USB 与无线调试共用同一条隧道。
/// 不配对、不连接新地址、不移除或覆盖已有映射。中断后等 adb 再次列出设备。
/// </summary>
public sealed class AdbReverse : IDisposable
{
    internal delegate Task<(int ExitCode, string Output)> Command(string path, string[] args, CancellationToken token);

    private readonly Action<string> _log;
    private readonly Func<bool>? _hasLiveConnection;
    private readonly Func<string?> _locate;
    private readonly Command _run;
    private readonly int _timeoutMs;
    private readonly CancellationTokenSource _cts = new();
    private readonly object _gate = new();
    private Task? _keepAliveTask;
    private bool _disposed;
    private volatile bool _active, _missing;
    private string? _lastMessage;

    /// <summary>上次检查时已存在正确映射，或创建成功。不代表手机已连接。</summary>
    public bool IsActive => _active;
    public bool AdbMissing => _missing;

    public AdbReverse(Action<string> log, Func<bool>? hasLiveConnection = null)
        : this(log, hasLiveConnection, LocateAdb, RunCommand) { }

    internal AdbReverse(Action<string> log, Func<bool>? hasLiveConnection, Func<string?> locate,
        Command run, int timeoutMs = 3000)
    {
        _log = log;
        _hasLiveConnection = hasLiveConnection;
        _locate = locate;
        _run = run;
        _timeoutMs = timeoutMs;
    }

    public void Start()
    {
        lock (_gate)
        {
            if (_disposed || _keepAliveTask != null) return;
            var token = _cts.Token;
            _keepAliveTask = Task.Run(() => KeepAliveLoop(token));
        }
    }

    private async Task KeepAliveLoop(CancellationToken token)
    {
        try
        {
            while (!token.IsCancellationRequested)
            {
                await CheckAsync(token).ConfigureAwait(false);
                await Task.Delay(4000, token).ConfigureAwait(false);
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { }
    }

    // 仅在状态改变时记录固定文本。设备标识、地址、命令行和原始错误均不写入日志。
    private void Report(string message, bool active = false)
    {
        _active = active;
        if (message == _lastMessage) return;
        _lastMessage = message;
        _log(message);
    }

    internal async Task CheckAsync(CancellationToken token)
    {
        try
        {
            if (_hasLiveConnection?.Invoke() == true) return;
            var path = _locate();
            _missing = path == null;
            if (path == null)
            {
                Report("未找到 adb.exe。请安装 platform-tools，桥接将自动重试。");
                return;
            }

            async Task<(int ExitCode, string Output)> Run(params string[] args)
            {
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
                timeout.CancelAfter(_timeoutMs);
                return await _run(path, args, timeout.Token).ConfigureAwait(false);
            }

            var devices = await Run("devices", "-l").ConfigureAwait(false);
            if (devices.ExitCode != 0)
            {
                Report("ADB 设备查询失败，请检查 platform-tools。");
                return;
            }
            var lines = Lines(devices.Output);
            if (lines.Length == 0 || lines[0] != "List of devices attached")
            {
                Report("无法识别 ADB 设备列表，暂停端口映射。");
                return;
            }
            if (lines.Length == 1)
            {
                Report("等待 ADB 设备。使用无线调试时，请先配对并连接电脑。");
                return;
            }
            // 连离线设备也计入总数，避免把映射误建到另一台手机。
            if (lines.Length > 2)
            {
                Report("发现多个 ADB 设备或通道，请只保留目标手机的一条连接。");
                return;
            }
            var fields = Words(lines[1]);
            if (fields.Length < 2 || fields[1] != "device" || fields[0][0] is '-' or '?')
            {
                Report(fields.Length >= 2 && fields[1] == "unauthorized"
                    ? "ADB 未授权，请在手机上确认调试授权。"
                    : "ADB 设备未就绪，请检查 USB 或无线调试连接。");
                return;
            }

            // 固定本轮查询与创建的目标，防止设备在两条命令之间切换。旧版 adb 仅提供序列号。
            var selector = "-s";
            var target = fields[0];
            var transport = fields.FirstOrDefault(s => s.StartsWith("transport_id:", StringComparison.Ordinal));
            if (transport != null)
            {
                target = transport["transport_id:".Length..];
                if (!ulong.TryParse(target, NumberStyles.None, CultureInfo.InvariantCulture, out var id) || id == 0)
                {
                    Report("ADB 通道标识无效，暂停端口映射。");
                    return;
                }
                selector = "-t";
            }

            if (_hasLiveConnection?.Invoke() == true) return;
            var list = await Run(selector, target, "reverse", "--list").ConfigureAwait(false);
            if (list.ExitCode != 0)
            {
                Report("ADB 反向映射查询失败，请检查设备连接及 platform-tools 版本。");
                return;
            }
            string endpoint = $"tcp:{Protocol.Port}";
            bool wireless = fields[0].Contains(':') || fields[0].Contains("_adb-tls-connect.", StringComparison.Ordinal);
            string ready = wireless ? "无线 ADB 反向映射已就绪。" : "ADB 反向映射已就绪。";
            foreach (var line in Lines(list.Output))
            {
                // 常见输出为「UsbFfs tcp:9000 tcp:9000」，部分版本省略前缀。
                var pair = Words(line);
                if (pair.Length is not (2 or 3))
                {
                    Report("无法识别 ADB 反向映射列表，保留现有映射。");
                    return;
                }
                if (pair[^2] != endpoint) continue;
                if (pair[^1] == endpoint) Report(ready, true);
                else Report($"手机端口 {Protocol.Port} 已映射到其他目标，已保留原映射。");
                return;
            }
            // 枚举期间手机可能刚连上。即使稍后出现竞争，也禁止 adb 替换别人的映射。
            if (_hasLiveConnection?.Invoke() == true) return;
            var create = await Run(selector, target, "reverse", "--no-rebind", endpoint, endpoint).ConfigureAwait(false);
            if (create.ExitCode == 0) Report(ready, true);
            else Report("ADB 反向映射创建失败，将重新检查设备和端口。");
        }
        catch (OperationCanceledException) when (!token.IsCancellationRequested)
        {
            Report("ADB 命令超时，稍后重试。");
        }
        catch (Exception e) when (e is IOException or System.ComponentModel.Win32Exception or
            UnauthorizedAccessException or InvalidOperationException)
        {
            Report("ADB 执行失败，请检查 platform-tools 是否可用。");
        }
    }

    private static string[] Lines(string text) =>
        text.Split(['\r', '\n'], StringSplitOptions.TrimEntries | StringSplitOptions.RemoveEmptyEntries);

    private static string[] Words(string text) =>
        text.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);

    internal static async Task<(int ExitCode, string Output)> RunCommand(
        string path, string[] args, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        var psi = new ProcessStartInfo(path)
        {
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false,
            CreateNoWindow = true,
        };
        foreach (var arg in args) psi.ArgumentList.Add(arg);
        using var process = Process.Start(psi) ?? throw new IOException();
        try
        {
            // 两个管道并行排空，避免 adb 因错误输出填满而阻塞。
            var output = process.StandardOutput.ReadToEndAsync(token);
            var errors = process.StandardError.BaseStream.CopyToAsync(Stream.Null, token);
            await Task.WhenAll(output, errors, process.WaitForExitAsync(token)).WaitAsync(token).ConfigureAwait(false);
            return (process.ExitCode, await output.ConfigureAwait(false));
        }
        finally
        {
            // 仅结束本次客户端进程，绝不结束整个进程树或共享的 ADB 服务。
            try { if (!process.HasExited) process.Kill(); }
            catch (InvalidOperationException) { }
            catch (System.ComponentModel.Win32Exception) { }
        }
    }

    /// <summary>
    /// 按常见位置找 adb.exe。找不到就说明用户没装 platform-tools，
    /// 这时通道 B 用不了 —— 这是正常情况，不是错误。
    /// </summary>
    private static string? LocateAdb()
    {
        const string exe = "adb.exe";

        // 1) PATH 里
        var pathVar = Environment.GetEnvironmentVariable("PATH") ?? string.Empty;
        foreach (var dir in pathVar.Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries))
        {
            try
            {
                var candidate = Path.Combine(dir.Trim(), exe);
                if (File.Exists(candidate)) return candidate;
            }
            catch
            {
                // PATH 里可能有非法路径项，跳过
            }
        }

        // 2) ANDROID_HOME / ANDROID_SDK_ROOT 指向的 SDK
        foreach (var varName in new[] { "ANDROID_HOME", "ANDROID_SDK_ROOT" })
        {
            var root = Environment.GetEnvironmentVariable(varName);
            if (string.IsNullOrWhiteSpace(root)) continue;
            try
            {
                var candidate = Path.Combine(root, "platform-tools", exe);
                if (File.Exists(candidate)) return candidate;
            }
            catch
            {
                // 环境变量里可能是非法路径，跳过
            }
        }

        // 3) 常见安装位置
        var candidates = new[]
        {
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "Android", "Sdk", "platform-tools", exe),
            @"C:\platform-tools\adb.exe",
            @"C:\adb\adb.exe",
            Path.Combine(AppContext.BaseDirectory, "platform-tools", exe),
        };

        foreach (var candidate in candidates)
        {
            try
            {
                if (File.Exists(candidate)) return candidate;
            }
            catch
            {
            }
        }

        return null;
    }

    public void Dispose()
    {
        lock (_gate)
        {
            if (_disposed) return;
            _disposed = true;
            _cts.Cancel();
            if (_keepAliveTask == null) _cts.Dispose();
            else _ = _keepAliveTask.ContinueWith(_ => _cts.Dispose(), TaskScheduler.Default);
        }
    }
}
