using System.Text;

namespace AirYoke;

/// <summary>独立的离线工具入口。无真实游戏、外部设备、网络监听或安装操作。</summary>
internal static class FaultBench
{
    public static int Main(string[] args)
    {
        Console.OutputEncoding = Encoding.UTF8;
        try
        {
            Console.WriteLine("AirYoke 4.0 RC2 · 双链路离线故障测试。使用模拟时钟和本地事件接收器。");
            if (args.Length == 0 || args is ["--stress"])
            {
                WireCheck.Run();
                ContinuityGateCheck.Run();
                F18LinkCheck.Run();
                ContinuityStress.Run();
                IncidentCheck.Run();
            }
            else if (args is ["--soak" or "--soak-live", var length] &&
                int.TryParse(length, out int minutes) && minutes is 30 or 120 or 480)
                ContinuityStress.Soak(minutes, args[0] == "--soak-live");
            else
            {
                Console.WriteLine("可用参数为 --stress、--soak 30、--soak 120、--soak 480。实时时钟模式使用 --soak-live 加分钟数。");
                return 2;
            }
            Console.WriteLine("全部选定检查通过。实际无线连接与模拟器表现需另行验证。");
            return 0;
        }
        catch (Exception e)
        {
            Console.Error.WriteLine($"检查未通过。{e.Message}");
            return 1;
        }
        finally
        {
            if (args.Length == 0 && !Console.IsInputRedirected && !Console.IsOutputRedirected)
            {
                Console.WriteLine("按任意键关闭。");
                Console.ReadKey(true);
            }
        }
    }
}
