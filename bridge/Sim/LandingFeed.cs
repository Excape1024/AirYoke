using System.Runtime.InteropServices;

namespace AirYoke.Bridge.Sim;

public sealed partial class SimConnectOutput
{
    internal LandingFeed? Landing { get; init; }

    internal PhoneSample ReadPhone()
    {
        lock (_stateLock)
        {
            var phone = _hasState ? PhoneSample.Read(_latest, _clock() - _lastInputMs) : default;
            return phone.Profile.HasValue ? phone with { Channel = _inputChannel, Generation = _inputGeneration } : default;
        }
    }
}

/// <summary>与飞控、回传手机的遥测完全分开的只读订阅。一条回包对应同一个游戏帧。</summary>
internal sealed class LandingFeed(Action<LandingClip> submit, Action<string> log, Func<long>? clock = null)
{
    internal const int Request = 902, PauseEvent = 903;
    private static readonly (string Name, string Units)[] Fields =
    [
        ("SIM ON GROUND", "Bool"),
        ("PLANE ALT ABOVE GROUND", "Feet"),
        ("VELOCITY WORLD Y", "Feet per second"),
        ("AIRSPEED INDICATED", "Knots"),
        ("GROUND VELOCITY", "Knots"),
        ("PLANE PITCH DEGREES", "Degrees"),
        ("PLANE BANK DEGREES", "Degrees"),
        ("G FORCE", "GForce"),
        ("IS SLEW ACTIVE", "Bool"),
        ("PLANE ALTITUDE", "Feet")
    ];

    private readonly System.Diagnostics.Stopwatch _time = System.Diagnostics.Stopwatch.StartNew();
    private readonly LandingRecorder _recorder = new(submit);
    private bool _paused, _warned, _ready;

    internal void Subscribe(IntPtr handle)
    {
        _paused = _warned = _ready = false;
        foreach (var (name, units) in Fields)
        {
            if (!SimConnectApi.Succeeded(SimConnectApi.SimConnect_AddToDataDefinition(handle,
                Request, name, units, SimConnectApi.DATATYPE_FLOAT64, 0, 0)))
            {
                log($"着陆复盘无法订阅 {name}，本次连接不生成记录。");
                return;
            }
        }
        if (!SimConnectApi.Succeeded(SimConnectApi.SimConnect_SubscribeToSystemEvent(handle, PauseEvent, "Pause_EX1")) ||
            !SimConnectApi.Succeeded(SimConnectApi.SimConnect_RequestDataOnSimObject(handle, Request,
                Request, SimConnectApi.OBJECT_ID_USER, SimConnectApi.PERIOD_SIM_FRAME, 0, 0, 0, 0)))
            log("着陆复盘订阅失败，操纵不受影响。");
    }

    internal void End() => _recorder.End();

    internal bool Dispatch(IntPtr data, uint size, uint id, SimConnectOutput sim)
    {
        if (id == SimConnectApi.RECV_ID_EVENT && size >= 24 && Marshal.ReadInt32(data, 16) == PauseEvent)
        {
            _paused = Marshal.ReadInt32(data, 20) != 0;
            if (_paused) End();
            return true;
        }
        if (id != SimConnectApi.RECV_ID_SIMOBJECT_DATA || size < 16 || Marshal.ReadInt32(data, 12) != Request)
            return false;
        if (_paused) return true;

        // 缺字段时其后的偏移会前移。定义号、字段数和消息长度必须全匹配。
        const int start = SimConnectApi.RecvOffsetSimObjectData;
        if (size < start + Fields.Length * sizeof(double) || Marshal.ReadInt32(data, 20) != Request ||
            Marshal.ReadInt32(data, SimConnectApi.RecvOffsetDefineCount) != Fields.Length)
        {
            End();
            if (!_warned) log("着陆复盘字段不完整，已跳过异常数据。");
            _warned = true;
            return true;
        }

        Span<double> v = stackalloc double[Fields.Length];
        for (int i = 0; i < v.Length; i++)
        {
            v[i] = BitConverter.Int64BitsToDouble(Marshal.ReadInt64(data, start + i * sizeof(double)));
            if (!double.IsFinite(v[i])) { End(); return true; }
        }
        // SDK 的 Bool 也可能以 -1 表示真。移机、无效或明显越界时切断时间线。
        if (v[8] != 0 || v[1] is < -100 or > 150000 || Math.Abs(v[2]) > 2000 ||
            v[3] is < 0 or > 3000 || v[4] is < 0 or > 3000 || Math.Abs(v[5]) > 91 ||
            Math.Abs(v[6]) > 181 || Math.Abs(v[7]) > 100 || v[9] is < -2000 or > 150000)
        {
            End();
            return true;
        }
        if (!_ready)
        {
            _ready = true;
            log("着陆复盘已收到模拟器数据。记录仅保存在本机 %LOCALAPPDATA%\\AirYoke\\Landings。");
        }
        long now = clock?.Invoke() ?? _time.ElapsedMilliseconds;
        _recorder.Record(new(now, v[0] != 0, v[1], v[9], v[2] * 60, v[3], v[4], -v[5], -v[6], v[7], sim.ReadPhone()));
        return true;
    }
}
