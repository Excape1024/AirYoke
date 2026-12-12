namespace AirYoke;

internal static class Checks
{
    public static async Task<int> Main()
    {
        int result = await Bridge.Program.Main(["--selftest"]);
        if (result != 0) return result;
        return await Bridge.Program.Main(["--linktest"]);
    }
}
