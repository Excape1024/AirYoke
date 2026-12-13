using AirYoke.Bridge;
using AirYoke.Bridge.Sim;

namespace AirYoke;

// 显式参数才运行。只在模拟器驻车且前轮起始关闭、回中时接受一次短测。
internal static class PanelCheck
{
    public static async Task<int> Run()
    {
        using var sim = new SimConnectOutput(Console.WriteLine);
        if (!sim.Connect()) return 2;
        await Task.Delay(2000);
        var start = sim.PanelSnapshot();
        Console.WriteLine(sim.ReadPanelSummary());
        if (!sim.CanCheckPanel || start.SteerLimit != 0 || !(Math.Abs(start.WheelAngle) < .5f) ||
            !(Math.Abs(start.SteerInput) < .03f))
        {
            Console.WriteLine("未满足静止驻车、初始关闭且回中条件，未提交指令");
            return 3;
        }
        var neutral = new Protocol.State(1, 0x81, 0, 0, 0, 0, 0, 0, 0, Session: 2300);
        bool ok = false;
        bool aligned = true;
        try
        {
            sim.Apply(neutral with { Command = 2, CommandId = 1 });
            await Task.Delay(450);
            Console.WriteLine("开启回读 " + sim.ReadPanelSummary());
            if (!sim.CanCheckPanel || !(sim.PanelSnapshot().SteerLimit > 0)) return 4;
            foreach (byte mode in new byte[] { 0 })
            {
                // 复核正式自动模式，不把驻车输入响应当作车轮已经转动。
                bool left = false, right = false;
                foreach (short input in new short[] { -6000, 6000 })
                {
                    for (int j = 0; j < 7; j++)
                    {
                        if (!sim.CanCheckPanel) return 5;
                        sim.Apply(neutral with {
                            Rudder = input, Steering = input, SteeringMode = mode
                        });
                        await Task.Delay(75);
                        float angle = sim.PanelSnapshot().WheelAngle;
                        if (input < 0) left |= angle < -.15f;
                        else right |= angle > .15f;
                    }
                    Console.WriteLine($"路径 {mode}，目标 {input}  " + sim.ReadSteeringSummary());
                    var snap = sim.PanelSnapshot();
                    aligned &= snap.SteerInput * input > 0 && sim.CheckPedal * input > 0 &&
                        Math.Abs(snap.SteerInput - sim.CheckPedal) < .02f;
                    sim.Apply(neutral);
                    await Task.Delay(360);
                }
                if (left && right) ok = true;
            }
        }
        finally
        {
            sim.Apply(neutral);
            await Task.Delay(250);
            if (sim.CanCheckPanel)
            {
                sim.Apply(neutral with { Command = 1, CommandId = 2 });
                await Task.Delay(500);
            }
            Console.WriteLine("结束回读 " + sim.ReadPanelSummary());
        }
        var end = sim.PanelSnapshot();
        Console.WriteLine($"脚蹬与转向同向 {aligned}，驻车轮角已响应 {ok}");
        if (end.SteerLimit != 0 || !(Math.Abs(end.WheelAngle) < .5f) || !(Math.Abs(end.SteerInput) < .03f)) return 6;
        return !aligned ? 7 : ok ? 0 : 8;
    }
}
