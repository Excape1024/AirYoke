using Microsoft.Win32;
using System.ComponentModel;
using System.Diagnostics;
using System.Security;
using System.Text.RegularExpressions;

namespace AirYoke.Bridge.Sim;

/// <summary>从本机 MSFS 2020 的安装记录定位原生库，所有候选都是绝对路径。</summary>
internal static class SimConnectLocator
{
    private const string PackageFamily = "Microsoft.FlightSimulator_8wekyb3d8bbwe";
    private const string StorePackages = @"Software\Classes\Local Settings\Software\Microsoft\Windows\CurrentVersion\AppModel\Repository\Packages";
    private const string SteamUninstall = @"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\Steam App 1250410";

    internal static IEnumerable<string> Candidates(Action<string> report)
    {
        // 非 Windows 平台只运行内存与回环自检，不访问本机安装记录。
        if (!OperatingSystem.IsWindows()) yield break;
        var roots = InstallDirectories(report)
            .Where(path => !string.IsNullOrWhiteSpace(path) && Path.IsPathFullyQualified(path))
            .Distinct(StringComparer.OrdinalIgnoreCase);

        foreach (var root in roots)
        {
            yield return Path.Combine(root!, SimConnectApi.DllName);
            yield return Path.Combine(root!, "Content", SimConnectApi.DllName);
        }
    }

    [System.Runtime.Versioning.SupportedOSPlatform("windows")]
    private static IEnumerable<string?> InstallDirectories(Action<string> report)
    {
        foreach (var process in Process.GetProcessesByName("FlightSimulator"))
        {
            using (process)
            {
                var file = ReadOptional(() => process.MainModule?.FileName, report);
                if (file != null) yield return Path.GetDirectoryName(file);
            }
        }

        // 商店注册项记录程序目录；UserCfg.opt 记录的可能只是另一个盘上的机模包。
        using (var packages = ReadOptional(() => Registry.CurrentUser.OpenSubKey(StorePackages), report))
        {
            foreach (var name in ReadOptional(() => packages?.GetSubKeyNames(), report) ?? [])
            {
                if (!name.StartsWith("Microsoft.FlightSimulator_", StringComparison.OrdinalIgnoreCase) ||
                    !name.EndsWith("__8wekyb3d8bbwe", StringComparison.OrdinalIgnoreCase)) continue;
                using var package = ReadOptional(() => packages!.OpenSubKey(name), report);
                yield return ReadOptional(() => package?.GetValue("PackageRootFolder") as string, report);
            }
        }

        yield return ReadOptional(() => Registry.GetValue(@"HKEY_LOCAL_MACHINE\" + SteamUninstall, "InstallLocation", null) as string, report);
        var steam = ReadOptional(() => Registry.GetValue(@"HKEY_CURRENT_USER\Software\Valve\Steam", "SteamPath", null) as string, report);
        if (!string.IsNullOrEmpty(steam) && Path.IsPathFullyQualified(steam))
        {
            foreach (var dir in SteamInstallDirectories(steam, report)) yield return dir;
        }

        yield return AppContext.BaseDirectory;
        yield return Path.Combine(AppContext.BaseDirectory, "SimConnect");

        string[] configs = [
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "Microsoft Flight Simulator", "UserCfg.opt"),
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Packages", PackageFamily, "LocalCache", "UserCfg.opt")
        ];
        foreach (var cfg in configs)
        {
            foreach (var line in ReadLines(cfg, report))
            {
                var match = Regex.Match(line, """^\s*InstalledPackagesPath\s+"([^"]+)"\s*$""", RegexOptions.IgnoreCase);
                if (match.Success) yield return match.Groups[1].Value;
            }
        }

        // 兼容旧 Xbox 安装布局，仅检查本地固定盘的一级目录。
        foreach (var drive in DriveInfo.GetDrives().Where(d => d.DriveType == DriveType.Fixed))
        {
            foreach (var folder in new[] { "XboxGames", "xbox", "" })
            {
                var root = Path.Combine(drive.Name, folder);
                if (!Directory.Exists(root)) continue;
                foreach (var dir in ReadOptional(() => Directory.GetDirectories(root, "Microsoft Flight Simulator*"), report) ?? [])
                {
                    // 排除同前缀的 2024 版及数字所有权包。
                    if (Regex.IsMatch(Path.GetFileName(dir), @"^Microsoft Flight Simulator(?:_\d+)?$", RegexOptions.IgnoreCase))
                        yield return dir;
                }
            }
        }
    }

    internal static IEnumerable<string> SteamInstallDirectories(string steam, Action<string> report)
    {
        var libraries = new[] { steam }.Concat(Values(Path.Combine(steam, "steamapps", "libraryfolders.vdf"), "path", report));
        foreach (var lib in libraries.Where(Path.IsPathFullyQualified).Distinct(StringComparer.OrdinalIgnoreCase))
        {
            var apps = Path.Combine(lib, "steamapps");
            foreach (var name in Values(Path.Combine(apps, "appmanifest_1250410.acf"), "installdir", report))
            {
                if (name.Length != 0 && name != "." && name != ".." && name.IndexOfAny(Path.GetInvalidFileNameChars()) < 0)
                    yield return Path.Combine(apps, "common", name);
            }
        }
    }

    private static IEnumerable<string> Values(string file, string key, Action<string> report)
    {
        foreach (var line in ReadLines(file, report))
        {
            var match = Regex.Match(line, """^\s*"([^"]+)"\s+"([^"]+)"\s*$""");
            if (match.Success && match.Groups[1].Value.Equals(key, StringComparison.OrdinalIgnoreCase))
                yield return match.Groups[2].Value.Replace(@"\\", @"\");
        }
    }

    private static string[] ReadLines(string file, Action<string> report) =>
        File.Exists(file) ? ReadOptional(() => File.ReadAllLines(file), report) ?? [] : [];

    private static T? ReadOptional<T>(Func<T?> read, Action<string> report) where T : class
    {
        try { return read(); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or SecurityException or Win32Exception or InvalidOperationException)
        {
            report(e.Message);
            return null;
        }
    }
}
