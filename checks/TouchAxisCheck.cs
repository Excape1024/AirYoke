using AirYoke.Bridge;
using AirYoke.Bridge.Link;
using AirYoke.Bridge.Sim;

namespace AirYoke;

internal static class TouchAxisCheck
{
    private static void Check(bool ok, string why)
    {
        if (!ok) throw new InvalidOperationException(why);
    }

    public static void Run()
    {
        long now = 1000;
        var events = new List<(uint Id, int Data)>();
        using var sim = new SimConnectOutput((id,data) => events.Add((id, unchecked((int)data))), () => now);
        var wire = Convert.FromHexString("C0A108182A00000000000000FF7F000080000000E80300005B000000FFFF1400000000000000000000000000791C");
        Check(Protocol.TryDecodeState(wire, out var touch) && !touch.Calibrated &&
            touch.TouchRudder && touch.ManualAxesReady && touch.Aircraft == AircraftProfile.Generic, "Kotlin vector");
        void Tick(Protocol.State? s)
        {
            events.Clear();
            if (s.HasValue) sim.Apply(s.Value);
            sim.TestTick();
        }
        bool Sent(uint id, int value) => events.Contains((id, value));
        void Readback(double input, double angle, double pedal, double surface)
        {
            sim.TestPanelValue(25, 1);
            sim.TestPanelValue(17, input);
            sim.TestPanelValue(16, angle);
            sim.TestPanelValue(32, pedal);
            sim.TestPanelValue(31, surface);
        }
        Readback(0,0,0,0);
        Tick(touch);
        Check(Sent(3,-16383) && Sent(33,16384) && !events.Any(e => e.Id is 1 or 2 or 4), "manual only");
        now += 450; Tick(touch);
        Check(Sent(3,-16383) && Sent(33,16384), "same sample must not switch routes");
        Readback(0,0,0,0); Tick(touch);
        Check(Sent(3,0) && Sent(40,-16383) && Sent(33,0) && Sent(34,16383), "single failover");
        Readback(1,7,.4,.1); Tick(touch);
        Check(Sent(40,-16383) && Sent(34,16383) && !events.Any(e => e.Id is 3 or 33), "keep working path");
        Tick(touch with { Rudder = -32767 });
        Check(Sent(40,0) && Sent(34,0) && Sent(3,16383) && Sent(33,-16384), "release prior path before reversing");
        sim.TestPanelValue(25,0);
        Tick(touch);
        Check(Sent(3,-16383) && Sent(33,0) && !events.Any(e => e.Id == 33 && e.Data != 0), "airborne");
        Readback(.3,0,.3,0);
        Tick(touch); now += 460; Readback(.3,0,.3,0); Tick(touch);
        Check(Sent(3,-16383) && Sent(33,16384), "pedal accepted, stationary wheel");
        Tick(touch with { Buttons = 0 });
        Check(Sent(3,0) && Sent(33,0), "loss of touch bit");
        Tick(touch with { Buttons = 0 }); Check(events.Count == 0, "legacy uncalibrated");
        Tick(touch with { Session = 0 }); Check(events.Count == 0, "no session");
        Tick(touch with { Flags = (byte)(touch.Flags | Protocol.FlagLinkProbe) });
        Check(events.Count == 0, "probe");
        Tick(touch); now += 181; Tick(null);
        Check(Sent(3,0) && Sent(33,0), "expire both at control age 201");
        Tick(null); Check(events.Count == 0, "do not reclaim neutral");
        Tick(touch); Tick(touch with { Flags = (byte)(touch.Flags | Protocol.FlagRelease) });
        Check(Sent(3,0) && Sent(33,0), "release");
        Console.WriteLine("Touch steering: wire, stale/neutral, axis feedback, fallback, reversals PASS");
    }

    public static int Verify(string file)
    {
        byte[] bytes = File.ReadAllBytes(file);
        Check(bytes.Length == 2048 * Protocol.StateSize, "vector length");
        var gate = new InputGate();
        long now = 5000;
        var events = new List<(uint Id, int Data)>();
        using var sim = new SimConnectOutput((id,data) => events.Add((id, unchecked((int)data))), () => now);
        Check(gate.Accept("loopback",new Protocol.State(0, Protocol.FlagLinkProbe,0,0,0,0,0,0,0,91),now), "probe");
        for (int i = 0; i < 2048; ++i)
        {
            now += 10;
            var packet = bytes.AsSpan(i * Protocol.StateSize, Protocol.StateSize);
            Check(Protocol.TryDecodeState(packet, out var s), "CRC");
            Check(s.Seq == i + 1 && !s.Calibrated && s.SampleAgeMs == 65535 && gate.Accept("loopback",s,now), "input gate");
            int raw = (i % 256 - 128) * 256;
            if (raw < -32767) raw = -32767;
            if (i % 256 == 255) raw = 32767;
            Check(s.Rudder == raw && s.TouchRudder == (raw != 0) && s.Steering == 0, "touch packet");
            events.Clear();
            sim.TestPanelValue(25,1);
            sim.Apply(gate.Last);
            sim.TestTick();
            Check(events.Contains((3u,(int)(-raw/32767f*16383))) && events.Contains((33u,(int)(raw/32767f*16384))), $"event {i}");
            Check(!events.Any(e => e.Id is 1 or 2 or 4), "touch never enables yoke/throttle");
        }
        Console.WriteLine("2048 Kotlin v8 touch packets -> C# CRC -> InputGate -> simulated event sink PASS");
        return 0;
    }
}
