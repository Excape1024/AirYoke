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
        TouchAxisCheck.Run();
        int result = await Bridge.Program.Main(["--selftest"]);
        if (result != 0) return result;
        return await Bridge.Program.Main(["--linktest"]);
    }
}
