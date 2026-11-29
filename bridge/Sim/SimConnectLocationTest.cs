namespace AirYoke.Bridge.Sim;

internal static class SimConnectLocationTest
{
    public static int Run()
    {
        var test = Directory.CreateTempSubdirectory("AirYoke-");
        try
        {
            var steam = Directory.CreateDirectory(Path.Combine(test.FullName, "Steam"));
            var apps = Directory.CreateDirectory(Path.Combine(steam.FullName, "steamapps"));
            var library = Directory.CreateDirectory(Path.Combine(test.FullName, "自定义 游戏库"));
            var manifest = Directory.CreateDirectory(Path.Combine(library.FullName, "steamapps"));
            string libraryPath = library.FullName.Replace(@"\", @"\\");
            File.WriteAllLines(Path.Combine(apps.FullName, "libraryfolders.vdf"), [
                "\"libraryfolders\"", "{", "\"1\"", "{", $"  \"path\"  \"{libraryPath}\"", "}", "}"
            ]);
            File.WriteAllText(Path.Combine(manifest.FullName, "appmanifest_1250410.acf"),
                "\"AppState\"\n{\n\t\"installdir\"\t\"自定义 MSFS 目录\"\n}");
            var paths = SimConnectLocator.SteamInstallDirectories(steam.FullName, Console.Error.WriteLine);
            string expected = Path.Combine(manifest.FullName, "common", "自定义 MSFS 目录");
            if (!paths.SequenceEqual([expected], StringComparer.OrdinalIgnoreCase))
                throw new InvalidDataException("自定义 Steam 游戏库解析失败。");

            string invalid = Path.Combine(test.FullName, SimConnectApi.DllName);
            File.WriteAllText(invalid, "这不是原生动态库");
            if (SimConnectApi.LoadClient(invalid, out var reason) != IntPtr.Zero || reason.Length == 0)
                throw new InvalidDataException("未能识别损坏的动态库。");
            string systemDll = Path.Combine(Environment.SystemDirectory, "version.dll");
            if (SimConnectApi.LoadClient(systemDll, out reason) != IntPtr.Zero || !reason.Contains("SimConnect_Open"))
                throw new InvalidDataException("未能识别缺少 SimConnect 接口的动态库。");
            Console.WriteLine("自定义 Steam 路径、中文与空格、无效动态库和缺失接口检查通过。");
            return 0;
        }
        finally
        {
            test.Delete(true);
        }
    }
}
