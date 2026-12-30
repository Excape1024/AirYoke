namespace AirYoke;

internal static class Checks
{
    public static async Task<int> Main(string[] args)
    {
        if (args.SequenceEqual(new[] { "--panel-check-stopped" })) return await PanelCheck.Run();
        if (args.SequenceEqual(new[] { "--panel-read" }))
        {
            // 只建立游戏数据订阅。不启动手机监听，不调用 Apply，不提交操纵事件。
            using var sim = new Bridge.Sim.SimConnectOutput(Console.WriteLine);
            if (!sim.Connect()) return 2;
            for (int i = 0; i < 5; i++)
            {
                await Task.Delay(1000);
                Console.WriteLine(sim.ReadPanelSummary());
            }
            return sim.TestAircraft.IsF18 ? 0 : 3;
        }
        if (args.Length == 2 && args[0] == "--touch-vectors") return TouchAxisCheck.Verify(args[1]);
        if (args.Length == 3 && args[0] == "--fbw-frames") return FbwFrames.Verify(args[1], args[2]);
        if (args is ["--incident-example", var folder]) return IncidentCheck.Example(folder);
        if (args is ["--landing-example", var path]) return LandingCheck.Example(path);
        if (args is ["--landing-check"]) return LandingCheck.Run();
        if (args is ["--tcp-check"]) return await TcpServerCheck.Run();
        if (args is ["--adb-check"]) { await AdbReverseCheck.Run(); return 0; }
        if (args is ["--f18-check"]) { F18LinkCheck.Run(); return 0; }
        if (args is ["--stress"]) { ContinuityStress.Run(); return 0; }
        if (args is ["--soak" or "--soak-live", var length] && int.TryParse(length, out int minutes)
            && minutes is 30 or 120 or 480)
        {
            ContinuityStress.Soak(minutes, args[0] == "--soak-live");
            return 0;
        }
        WireCheck.Run();
        ContinuityGateCheck.Run();
        IncidentCheck.Run();
        await AdbReverseCheck.Run();
        int tcpResult = await TcpServerCheck.Run();
        if (tcpResult != 0) return tcpResult;
        F18LinkCheck.Run();
        LandingCheck.Run();
        TouchAxisCheck.Run();
        int result = await Bridge.Program.Main(["--selftest"]);
        if (result != 0) return result;
        return await Bridge.Program.Main(["--linktest"]);
    }
}
