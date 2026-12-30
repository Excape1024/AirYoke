using System.Runtime.InteropServices;

namespace AirYoke.Bridge.Sim;

/// <summary>
/// 通过 SimConnect 把手机发来的操纵量送进模拟器。
///
/// ## 既有操纵轴的事件名与方向实测
///
/// 见 <see cref="AxisSignProbe"/>。实测结论（在 F/A-18E 与 A320neo 上均验证）：
///
/// | 轴 | 事件 | 方向 |
/// |---|---|---|
/// | 副翼 | `AXIS_AILERONS_SET` | 反号，需取负 |
/// | 升降舵 | `AXIS_ELEVATOR_SET` | 反号，需取负 |
/// | 方向舵 | `AXIS_RUDDER_SET` | 反号，需取负 |
/// | 油门 | `AXIS_THROTTLE_SET` | 同号 |
///
/// 新增前轮轴 `AXIS_STEERING_SET` 按 SDK 定义同号输出，游戏内响应仍需地面验收。
///
/// 注意 `AXIS_AILERON_SET`（单数）是**无效的**，必须用 `AXIS_AILERONS_SET`（复数）。
///
/// ## 线程模型
///
/// **SimConnect 不是线程安全的**，所有调用必须来自同一个线程。
/// 所以 [Apply] 只把最新一帧存下来（加锁），真正的发送与消息泵都在
/// [PumpLoop] 这一个线程里做。
/// </summary>
public sealed partial class SimConnectOutput : ISimOutput
{
    // ---- 事件 ID ----
    private const uint EvAileron = 1;
    private const uint EvElevator = 2;
    private const uint EvRudder = 3;
    private const uint EvThrottle = 4;

    // 反推专用。实测结论：反推**不在油门轴上** ——
    // 轴的负向最末端虽然有一小段反推区，但最多只能把反推装置推到 4%，
    // 而按住 F2 能到 18.58%（用户实测，ECAM 出现 REV、发动机声音明显变大）。
    // 所以反推必须走"增减推力"事件，也就是 F2 走的那条路。
    private const uint EvThrottleDecr = 5;
    private const uint EvThrottleIncr = 6;
    private const uint EvReverseHold = 7;

    private const uint EvGearToggle = 10;
    private const uint EvFlapsUp = 11;
    private const uint EvFlapsDown = 12;
    private const uint EvApMaster = 13;
    private const uint EvParkingBrakes = 14;
    private const uint EvPause = 15;
    private const uint EvBrakeLeft = 20, EvBrakeRight = 21, EvParkingSet = 22;
    private const uint EvSpoilersSet = 23, EvSpoilersArm = 24;
    private const uint EvFlaps1 = 25, EvFlaps2 = 26, EvFlaps3 = 27;
    private const uint EvApDisconnect = 28;
    private const uint EvThrottle1 = 30, EvThrottle2 = 31;
    private const uint EvFlapsSet = 32;
    private const uint EvSteering = 33;
    private readonly AircraftTelemetry _aircraftTelemetry;
    private byte _activeAircraft;
    private volatile bool _requireThrottleRelease;
    private long _throttleValidThrough = -1;
    private bool _pendingRelease, _throttleFailed;
    private byte ThrottleStatus()
    {
        if (_requireThrottleRelease) return Protocol.SystemThrottleRearm;
        return _clock() <= Interlocked.Read(ref _throttleValidThrough) ? Protocol.SystemThrottleWriting : (byte)0;
    }
    private bool _customReverse;
    private int _idleLeft, _idleRight;

    // ---- 遥测订阅 ----
    private const uint DefineTelemetry = 1;
    private const uint RequestTelemetry = 1;

    /// <summary>遥测字段数。顺序见 <see cref="DefineTelemetryFields"/>。</summary>
    private const int TelemetryFieldCount = 33;
    private const int FieldFlapsCount = 14;

    private const int FieldSpoilers = 9;
    private const int FieldThrottleLever = 10;
    private const int FieldAutothrottle = 11;

    /// <summary>轴量满量程。SimConnect 的轴事件用 ±16383。</summary>
    private const float AxisFullScale = 16383f;

    /// <summary>油门轴在"慢车"处的取值（本 App 的 0 映射到这里）。</summary>
    private const int IdleAxisData = -16383;

    /// <summary>连续操纵每 10ms 读取最新快照；不回放积压帧。</summary>
    private const int SendIntervalMs = 10;

    /// <summary>
    /// 反推区里每 20ms 发几个 <c>THROTTLE_DECR</c>。滑条推到底时约合 100 步/秒。
    ///
    /// 这个数只能靠手感定：太小则反推迟迟进不去，太大则一次跳到底、没有过渡。
    /// </summary>
    private const double ReverseStepsPerTick = 2.0;

    /// <summary>退出反推时发几次 <c>THROTTLE_INCR</c>，确保真的从反推区里出来。</summary>
    private const int ExitReverseSteps = 8;

    private readonly Action<string> _log;
    private readonly Action<uint, uint>? _eventSink;
    private readonly Func<long> _clock = () => Environment.TickCount64;
    private readonly CancellationTokenSource _cts = new();
    private readonly object _stateLock = new();

    private IntPtr _handle = IntPtr.Zero;
    private SimConnectApi.DispatchProc? _dispatch;
    private Task? _pumpTask;

    private Protocol.State _latest;
    private byte _inputChannel;
    private int _inputGeneration;
    private bool _hasState;
    private long _lastInputMs;
    private long _aircraftReadyAfter;
    private long _lastTelemetryMs;
    private bool _braking;
    private bool _yokeWriting;
    private bool _rudderWriting;
    private bool _steeringWriting;
    private long _lastAuxMs;
    private ushort _lastButtons;
    private bool _apDisconnectActive;
    private long _lastApDisconnectMs;

    /// <summary>当前是否处于反推状态。用于在进/出反推的那一刻做一次性的切换动作。</summary>
    private bool _inReverse;

    /// <summary>
    /// 反推步进的攒数器。
    ///
    /// 滑条深度是连续的，而 <c>THROTTLE_DECR</c> 是离散的"减一步"。
    /// 不攒的话，浅反推（比如 0.3）每拍算出来不到 1 步，会被取整成 0 —— 永远推不进去。
    /// </summary>
    private double _reverseAccum;
    private long _lastReverseStepMs;

    private double _lastSendMs;

    /// <summary>遥测字段，顺序见 <see cref="DefineTelemetryFields"/>。</summary>
    private readonly double[] _telemetry = new double[TelemetryFieldCount];
    private readonly long[] _telemetryTimes = new long[TelemetryFieldCount];

    public SimConnectOutput(Action<string> log)
    {
        _log = log;
        _aircraftTelemetry = new AircraftTelemetry(log, _clock);
    }

    // 自检使用内存事件接收器，完全不加载或连接模拟器。
    internal SimConnectOutput(Action<uint, uint> eventSink, Func<long> clock)
    {
        _log = _ => { };
        _eventSink = eventSink;
        _clock = clock;
        _aircraftTelemetry = new AircraftTelemetry(_log, clock);
    }
    internal void TestTick() => SendLatest();
    internal AircraftTelemetry TestAircraft => _aircraftTelemetry;
    internal void TestFlapsCount(double count)
    {
        lock (_telemetry) { _telemetry[FieldFlapsCount] = count; _telemetryTimes[FieldFlapsCount] = _clock(); }
    }

    public string Name => "SimConnect";

    public bool IsConnected => _handle != IntPtr.Zero;

    // ---------------- 连接 ----------------

    public bool Connect()
    {
        if (_handle != IntPtr.Zero) return true;

        if (!SimConnectApi.EnsureLoaded())
        {
            _log(SimConnectApi.LoadError);
            return false;
        }

        _dispatch = OnDispatch;

        int hr = SimConnectApi.SimConnect_Open(
            out IntPtr handle, "AirYoke Bridge", IntPtr.Zero, 0, IntPtr.Zero, 0);

        if (!SimConnectApi.Succeeded(hr))
        {
            _log($"已加载 {SimConnectApi.ResolvedPath}，等待模拟器接受连接（HRESULT=0x{hr:X8}）。");
            return false;
        }

        _handle = handle;
        lock (_telemetry) { Array.Clear(_telemetry); Array.Clear(_telemetryTimes); }

        MapEvents();
        SubscribeTelemetry();
        _aircraftTelemetry.Subscribe(_handle);
        Landing?.Subscribe(_handle);

        _pumpTask = Task.Run(() => PumpLoop(_cts.Token));
        _log($"已连接模拟器，SimConnect.dll = {SimConnectApi.ResolvedPath}");
        return true;
    }

    private void MapEvents()
    {
        // 事件名是实测确认过的：AXIS_AILERONS_SET 是复数，单数那个无效
        Map(EvAileron, "AXIS_AILERONS_SET");
        Map(EvElevator, "AXIS_ELEVATOR_SET");
        Map(EvRudder, "AXIS_RUDDER_SET");
        Map(EvRudderSet, "RUDDER_SET");
        Map(EvSteering, "AXIS_STEERING_SET");
        Map(EvSteerSet, "STEERING_SET");
        Map(EvNws, "NOSE_WHEEL_STEERING_LIMIT_SET");
        Map(EvGearUp, "GEAR_UP");
        Map(EvGearDown, "GEAR_DOWN");
        Map(EvTrimUp, "ELEV_TRIM_UP");
        Map(EvTrimDown, "ELEV_TRIM_DN");
        Map(EvThrottle, "AXIS_THROTTLE_SET");
        Map(EvThrottle1, "THROTTLE1_AXIS_SET_EX1");
        Map(EvThrottle2, "THROTTLE2_AXIS_SET_EX1");
        Map(EvThrottleDecr, "THROTTLE_DECR");
        Map(EvThrottleIncr, "THROTTLE_INCR");
        Map(EvReverseHold, "THROTTLE_REVERSE_THRUST_HOLD");

        Map(EvGearToggle, "GEAR_TOGGLE");
        Map(EvFlapsUp, "FLAPS_UP");
        Map(EvFlapsDown, "FLAPS_DOWN");
        Map(EvApMaster, "AP_MASTER");
        Map(EvApDisconnect, "AUTOPILOT_OFF");
        Map(EvParkingBrakes, "PARKING_BRAKES");
        Map(EvPause, "PAUSE_TOGGLE");
        Map(EvBrakeLeft, "AXIS_LEFT_BRAKE_SET");
        Map(EvBrakeRight, "AXIS_RIGHT_BRAKE_SET");
        Map(EvParkingSet, "PARKING_BRAKE_SET");
        Map(EvFbwParkOn, "PARKING_BRAKES_ON");
        Map(EvFbwParkOff, "PARKING_BRAKES_OFF");
        Map(EvSpoilersSet, "SPOILERS_SET");
        Map(EvSpoilersArm, "SPOILERS_ARM_SET");
        Map(EvFlaps1, "FLAPS_1");
        Map(EvFlaps2, "FLAPS_2");
        Map(EvFlaps3, "FLAPS_3");
        Map(EvFlapsSet, "FLAPS_SET");
    }

    private void Map(uint id, string name)
    {
        int hr = SimConnectApi.SimConnect_MapClientEventToSimEvent(_handle, id, name);
        if (!SimConnectApi.Succeeded(hr))
        {
            _log($"事件 {name} 映射失败 0x{hr:X8}（该事件可能不存在，不影响其它功能）");
        }
    }

    /// <summary>
    /// 订阅回传手机的遥测。
    ///
    /// 每一项单独一个 data definition —— 把多个 SimVar 打包进同一个定义时，
    /// 只要有一个名字无效，后面的条目就会整体前移，而读取端的偏移是写死的，
    /// 结果就是读到别的变量的值，且毫无报错。这个坑在标定阶段踩过一次。
    /// </summary>
    private void SubscribeTelemetry()
    {
        var fields = DefineTelemetryFields();
        for (int i = 0; i < fields.Length; i++)
        {
            uint defineId = DefineTelemetry + (uint)i;
            uint requestId = RequestTelemetry + (uint)i;

            SimConnectApi.SimConnect_AddToDataDefinition(
                _handle, defineId, fields[i].Name, fields[i].Units,
                SimConnectApi.DATATYPE_FLOAT64, 0f, 0);

            SimConnectApi.SimConnect_RequestDataOnSimObject(
                _handle, requestId, defineId, SimConnectApi.OBJECT_ID_USER,
                SimConnectApi.PERIOD_SIM_FRAME, 0, 0, 0, 0);
        }
    }

    private static (string Name, string Units)[] DefineTelemetryFields() => new[]
    {
        ("AIRSPEED INDICATED", "Knots"),
        ("PLANE ALTITUDE", "Feet"),
        ("PLANE HEADING DEGREES MAGNETIC", "Degrees"),
        ("PLANE PITCH DEGREES", "Degrees"),
        ("PLANE BANK DEGREES", "Degrees"),
        ("VERTICAL SPEED", "Feet per minute"),
        ("GEAR HANDLE POSITION", "Bool"),
        ("FLAPS HANDLE INDEX", "Number"),
        ("AUTOPILOT MASTER", "Bool"),
        ("SPOILERS HANDLE POSITION", "Percent Over 100"),
        // 仅供原版兼容；第三方空客必须使用独立杆位，不能把该值当成座舱杆角。
        ("GENERAL ENG THROTTLE LEVER POSITION:1", "Percent Over 100"),
        // 仅显示自动油门状态，不从它学习卡位。
        ("AUTOTHROTTLE ACTIVE", "Bool"),
        ("SPOILERS ARMED", "Bool"),
        ("BRAKE PARKING INDICATOR", "Bool"),
        ("FLAPS NUM HANDLE POSITIONS", "Number"),
        // 专属回读均为独立订阅，缺少其中一项不能使通用遥测失效。
        ("NOSEWHEEL MAX STEERING ANGLE", "Degrees"),
        // 使用本机游戏外部模型 c_wheel 动画绑定的第零个起落架接地点。
        ("GEAR STEER ANGLE:0", "Degrees"),
        ("STEER INPUT CONTROL", "Percent Over 100"),
        ("GEAR CENTER POSITION", "Percent Over 100"),
        ("GEAR LEFT POSITION", "Percent Over 100"),
        ("GEAR RIGHT POSITION", "Percent Over 100"),
        ("AIRSPEED MACH", "Mach"),
        ("INCIDENCE ALPHA", "Degrees"),
        ("G FORCE", "GForce"),
        ("ELEVATOR TRIM PCT", "Percent Over 100"),
        ("SIM ON GROUND", "Bool"),
        ("GENERAL ENG THROTTLE LEVER POSITION:2", "Percent Over 100"),
        ("TURB ENG N1:1", "Percent"),
        ("TURB ENG N1:2", "Percent"),
        ("GROUND VELOCITY", "Knots"),
        ("GEAR CENTER STEER ANGLE", "Degrees"),
        ("RUDDER POSITION", "Percent Over 100"),
        ("RUDDER PEDAL POSITION", "Percent Over 100"),
    };

    // ---------------- 发送 ----------------

    /// <summary>由桥接主循环调用。只记录，不做 I/O（SimConnect 不是线程安全的）。</summary>
    public void Apply(in Protocol.State state) => ApplyControl(state, 0, 0);

    internal void ApplyControl(in Protocol.State state, byte channel, int generation)
    {
        lock (_stateLock)
        {
            long now = _clock();
            // 涉及交还的边沿不能被两次输出之间的新快照覆盖。
            if (_hasState && ((_latest.Flags & Protocol.FlagRelease) != 0 ||
                _latest.Session != state.Session ||
                (_latest.ThrottleEngaged && now - _lastInputMs + _latest.ControlAgeMs > Protocol.ControlLimitMs)))
                _pendingRelease = true;
            _latest = state;
            _inputChannel = channel;
            _inputGeneration = generation;
            _hasState = true;
            _lastInputMs = now;
        }
    }

    private void PumpLoop(CancellationToken token)
    {
        while (!token.IsCancellationRequested)
        {
            // 收消息（必须与发送在同一线程）
            SimConnectApi.SimConnect_CallDispatch(_handle, _dispatch!, IntPtr.Zero);
            if (_handle == IntPtr.Zero) return;
            _aircraftTelemetry.Poll(_handle);

            double now = Environment.TickCount64;
            if (now - _lastSendMs >= SendIntervalMs)
            {
                _lastSendMs = now;
                SendLatest();
            }

            Thread.Sleep(4);
        }
    }

    private void SendLatest()
    {
        if (_clock() < Interlocked.Read(ref _aircraftReadyAfter)) return;
        Protocol.State state;
        long now, elapsed;
        bool releaseFirst, expired;
        lock (_stateLock)
        {
            if (!_hasState) return;
            now = _clock();
            elapsed = Math.Max(0, now - _lastInputMs);
            state = _latest;
            releaseFirst = _pendingRelease;
            _pendingRelease = false;
            expired = elapsed > Protocol.SessionLimitMs || elapsed + state.ControlAgeMs > Protocol.ControlLimitMs ||
                (state.Flags & Protocol.FlagRelease) != 0;
            if (expired) _hasState = false;
        }

        if (releaseFirst || expired)
        {
            // 空闲心跳本身就间隔 200ms，不能因空闲抖动反复要求交还。
            bool interlock = releaseFirst || state.ThrottleEngaged || (state.Flags & Protocol.FlagRelease) != 0;
            ReleaseMomentary(interlock);
            _lastButtons = 0;
            if (expired) return;
        }

        bool f18 = state.Aircraft == AircraftProfile.F18;
        bool fbw = state.Aircraft == AircraftProfile.FlyByWire;
        if (!fbw) ResetFbwHandles();
        if (state.Aircraft > AircraftProfile.F18 || f18 && !_aircraftTelemetry.IsF18)
        {
            ReleaseMomentary();
            _lastButtons = 0;
            return;
        }
        if (f18) ApplyPanel(state);
        // 姿态与触控分开到期。仅在写入状态切换时发送一次回中。
        bool yokeWriting = elapsed + state.SampleAgeMs <= Protocol.SampleLimitMs &&
            state.Calibrated && (state.Session == 0 || (state.Flags & Protocol.FlagYokeEnabled) != 0);
        if (yokeWriting || _yokeWriting)
        {
            SendAxis(EvAileron, yokeWriting ? -state.AileronNorm : 0);
            SendAxis(EvElevator, yokeWriting ? -state.ElevatorNorm : 0);
        }
        _yokeWriting = yokeWriting;
        bool rudderWriting = state.ManualAxesReady && state.Rudder != 0;
        WriteRudder(rudderWriting ? -state.RudderNorm : 0, now);

        if (f18 || state.Aircraft == AircraftProfile.Generic && _aircraftTelemetry.IsF18)
            ApplySteering(state, f18 ? state.Steering / Protocol.AxisMax : state.RudderNorm, now);
        else
        {
            bool steeringWriting = state.Aircraft == AircraftProfile.Generic && rudderWriting;
            WriteGenericWheel(steeringWriting ? state.RudderNorm : 0, now);
        }

        _throttleFailed = false;
        bool writing = false;
        if (_activeAircraft != state.Aircraft)
        {
            ReleaseCustomReverse();
            if (_inReverse) SendThrottle(0);
            _activeAircraft = state.Aircraft;
            _requireThrottleRelease = true;
        }
        // 机模切换、反馈中断后必须看到交还状态，禁止恢复旧的接管指令。
        if (!state.ThrottleEngaged) _requireThrottleRelease = false;
        if (state.Aircraft is AircraftProfile.IniBuilds or AircraftProfile.FlyByWire)
        {
            var engine = _aircraftTelemetry.Read(state.Aircraft);
            if (fbw) ApplyFbwHandles(state, engine.Handles, now);
            if (state.ThrottleEngaged && !_requireThrottleRelease && engine.TryAxes(state.ThrottleNorm, out int left, out int right))
            {
                Transmit(EvThrottle1, unchecked((uint)left));
                Transmit(EvThrottle2, unchecked((uint)right));
                engine.TryAxes(0, out _idleLeft, out _idleRight);
                _customReverse = state.ThrottleNorm < 0;
                writing = true;
            }
            else
            {
                ReleaseCustomReverse();
                if (state.ThrottleEngaged) _requireThrottleRelease = true;
            }
        }
        else if (state.ThrottleEngaged && !_requireThrottleRelease)
        {
            if (f18 && !F18LeversReady()) _requireThrottleRelease = true;
            else
            {
                SendThrottle(f18 ? Math.Max(0, state.ThrottleNorm) : state.ThrottleNorm);
                writing = true;
            }
        }
        else if (_inReverse) SendThrottle(0f);

        if (_throttleFailed) _requireThrottleRelease = true;
        Interlocked.Exchange(ref _throttleValidThrough, writing && !_throttleFailed
            ? now - elapsed + Protocol.ControlLimitMs - state.ControlAgeMs : -1);

        bool braking = (state.Buttons & 0x100) != 0;
        if (braking || _braking)
        {
            uint amount = unchecked((uint)(braking ? 16383 : -16383));
            Transmit(EvBrakeLeft, amount); Transmit(EvBrakeRight, amount);
        }
        _braking = braking;
        // 专用关闭事件可安全重发；首次立即发送，随后最多 10Hz。
        bool disconnect = (state.Buttons & Protocol.ButtonApDisconnect) != 0;
        if (disconnect && (!_apDisconnectActive || _clock() - _lastApDisconnectMs >= 100))
        {
            Transmit(EvApDisconnect);
            _lastApDisconnectMs = _clock();
        }
        _apDisconnectActive = disconnect;
        // 有效位由手机限时发送。重复设置是幂等的，结束后让机内自动系统接管。
        if (_clock() - _lastAuxMs >= 100)
        {
            _lastAuxMs = _clock();
            if (!fbw && (state.Buttons & 0x200) != 0) Transmit(EvParkingSet, (state.Buttons & 0x400) != 0 ? 1u : 0u);
            if ((state.Buttons & 0x800) != 0) Transmit(EvSpoilersArm, (state.Buttons & 0x1000) != 0 ? 1u : 0u);
            if ((state.Buttons & 0x2000) != 0) Transmit(EvSpoilersSet, (uint)Math.Round((state.Aux & 1023) * 16383.0 / 1023));
            if (!fbw && (state.Buttons & 0x4000) != 0)
            {
                int index = (state.Aux >> 10) & 63;
                if (state.Aircraft is AircraftProfile.Generic or AircraftProfile.F18)
                {
                    int count = ReadFlapsCount();
                    if (count >= 2 && index < count)
                        Transmit(EvFlapsSet, (uint)Math.Round(index * 16383.0 / (count - 1)));
                }
                else
                {
                    uint? flapEvent = index switch
                    { 0 => EvFlapsUp, 1 => EvFlaps1, 2 => EvFlaps2, 3 => EvFlaps3, 4 => EvFlapsDown, _ => null };
                    if (flapEvent.HasValue) Transmit(flapEvent.Value);
                }
            }
        }

        // A32NX 只接收绝对目标，不再并发触发旧按钮的翻转与收放事件。
        SendButtons(fbw ? (ushort)(state.Buttons & ~(ButtonMask.ParkingBrake | ButtonMask.FlapsUp | ButtonMask.FlapsDown)) : state.Buttons);
    }

    private void ReleaseMomentary(bool interlock = true)
    {
        ResetFbwHandles();
        Interlocked.Exchange(ref _throttleValidThrough, -1);
        ReleaseCustomReverse();
        if (interlock) _requireThrottleRelease = _activeAircraft != AircraftProfile.Asobo;
        _apDisconnectActive = false;
        if (_inReverse) SendThrottle(0f);
        if (_braking)
        {
            Transmit(EvBrakeLeft, unchecked((uint)-16383));
            Transmit(EvBrakeRight, unchecked((uint)-16383));
            _braking = false;
        }
        if (_yokeWriting) { SendAxis(EvAileron, 0); SendAxis(EvElevator, 0); }
        WriteRudder(0, _clock());
        _genericWheel.Reset();
        WriteSteering(0, _steerEvent);
        _yokeWriting = false; _rudderWriting = false;
    }

    private void ReleaseCustomReverse()
    {
        if (!_customReverse) return;
        // 只对仍然加载的同一机模发送缓存的慢车轴值；切机后不能使用旧标定。
        if ((_aircraftTelemetry.Read(_activeAircraft).Flags & 16) == 0)
        {
            Transmit(EvThrottle1, unchecked((uint)_idleLeft));
            Transmit(EvThrottle2, unchecked((uint)_idleRight));
        }
        _customReverse = false;
    }

    /// <summary>
    /// 把本 App 的油门语义（−1 = 全反推、0 = 慢车、+1 = 满推力）送进模拟器。
    ///
    /// ## 正推力：走轴
    ///
    /// `AXIS_THROTTLE_SET` 的 −16383..+16383 线性对应手柄 0..1，一步到位。
    ///
    /// ## 反推：走增减事件，不走轴
    ///
    /// 反推**不在轴上**。轴的最负端确实有一小段反推区，但 13 点扫描实测它最多只能
    /// 把反推装置推到 **4%**；而按住 F2（等价于持续发 `THROTTLE_DECR`）能到
    /// **18.58%** —— 用户实测那一次 ECAM 出现了 REV 字样、发动机声音明显变大。
    ///
    /// 所以反推照 F2 的做法来：轴压在慢车，另用增减事件把手柄推进反推区。
    /// 滑条越深推得越快，回到正区就把反推收掉。
    /// </summary>
    private void SendThrottle(float normalized)
    {
        if (normalized >= 0f)
        {
            if (_inReverse)
            {
                // 退出反推。多发几次 INCR，确保真的从反推区里出来 ——
                // 只发一次可能只是把反推减小一点，手柄仍留在反推区内。
                if (_activeAircraft != AircraftProfile.Generic)
                    for (int i = 0; i < ExitReverseSteps; i++) Transmit(EvThrottleIncr);
                Transmit(EvReverseHold, 0);
                _inReverse = false;
                _reverseAccum = 0;
            }

            uint data = (uint)(int)(Math.Clamp(normalized, 0f, 1f) * 32766f - 16383f);
            Transmit(EvThrottle, data);
            return;
        }

        // ---- 反推区 ----
        if (!_inReverse)
        {
            Transmit(EvReverseHold, 1);
            _inReverse = true;
            _lastReverseStepMs = _clock() - 20;
        }

        // 轴压在慢车：轴量若还停在别处，会把刚推进去的反推顶回来
        Transmit(EvThrottle, unchecked((uint)IdleAxisData));

        long elapsed = Math.Clamp(_clock() - _lastReverseStepMs, 0, 50);
        _lastReverseStepMs = _clock();
        _reverseAccum += Math.Abs(normalized) * ReverseStepsPerTick * elapsed / 20.0;
        int steps = (int)_reverseAccum;
        _reverseAccum -= steps;
        for (int i = 0; i < steps; i++) Transmit(EvThrottleDecr);
    }

    private void SendAxis(uint eventId, float normalized)
    {
        uint data = (uint)(int)Math.Clamp(normalized * AxisFullScale, -AxisFullScale, AxisFullScale);
        Transmit(eventId, data);
    }

    private void SendSteering(float normalized)
    {
        // SDK 定义前轮轴为 ±16384；不更改机内前轮转向启用状态或转角限制。
        Transmit(EvSteering, unchecked((uint)(int)(Math.Clamp(normalized, -1f, 1f) * 16384f)));
    }

    /// <summary>
    /// 按键按下沿触发一次。
    ///
    /// 只发"新按下的位"，不做重复发送 —— 这些是切换类事件，
    /// 按住不放会疯狂开关。
    /// </summary>
    private void SendButtons(ushort buttons)
    {
        ushort pressed = (ushort)(buttons & ~_lastButtons);
        _lastButtons = buttons;
        if (pressed == 0) return;

        if ((pressed & ButtonMask.Gear) != 0) Transmit(EvGearToggle);
        if ((pressed & ButtonMask.FlapsUp) != 0) Transmit(EvFlapsUp);
        if ((pressed & ButtonMask.FlapsDown) != 0) Transmit(EvFlapsDown);
        if ((pressed & ButtonMask.Autopilot) != 0 && (buttons & Protocol.ButtonApDisconnect) == 0) Transmit(EvApMaster);
        if ((pressed & ButtonMask.ParkingBrake) != 0) Transmit(EvParkingBrakes);
        if ((pressed & ButtonMask.Pause) != 0) Transmit(EvPause);
    }

    private void Transmit(uint eventId) => Transmit(eventId, 0);

    private void Transmit(uint eventId, uint data)
    {
        if (_eventSink != null) { _eventSink(eventId, data); return; }
        int result = SimConnectApi.SimConnect_TransmitClientEvent(
            _handle, SimConnectApi.OBJECT_ID_USER, eventId, data, 0,
            SimConnectApi.EVENT_FLAG_GROUPID_IS_PRIORITY);
        if (!SimConnectApi.Succeeded(result) && eventId is EvFlapsUp or EvFlapsDown or EvFlaps1 or EvFlaps2
            or EvFlaps3 or EvFlapsSet or EvParkingSet or EvFbwParkOn or EvFbwParkOff)
            _log($"襟翼或驻车事件 {eventId} 提交失败，参数 {data}，错误 0x{result:X8}");
        if (!SimConnectApi.Succeeded(result) && eventId is EvRudder or EvRudderSet or >= EvSteering and <= EvTrimDown)
        {
            if (_clock() - _lastPanelError > 1000)
            {
                _log($"模拟器事件 {eventId} 提交失败 0x{result:X8}");
                _lastPanelError = _clock();
            }
            if (eventId is EvSteering or EvSteerSet) _steerStatus = 4;
        }
        if (!SimConnectApi.Succeeded(result) && eventId is EvThrottle or EvThrottle1 or EvThrottle2 or
            EvThrottleDecr or EvThrottleIncr or EvReverseHold)
        {
            _throttleFailed = true;
            _log($"油门事件 {eventId} 提交失败 (0x{result:X8})，请交还后重新接管。");
        }
    }

    // ---------------- 遥测 ----------------

    public Protocol.Telemetry BuildTelemetry(int seq)
    {
        Protocol.State input;
        lock (_stateLock) input = _latest;
        byte selected = input.Aircraft;
        bool fbw = selected == AircraftProfile.FlyByWire;
        var engine = _aircraftTelemetry.Read(selected);
        // 一次性快照，避免逐个字段加锁（每 100ms 一次，锁本身不贵，但读 11 次没必要）
        Span<double> f = stackalloc double[TelemetryFieldCount];
        bool complete = IsConnected && _clock() >= Interlocked.Read(ref _aircraftReadyAfter);
        lock (_telemetry)
        {
            for (int i = 0; i < TelemetryFieldCount; i++)
            {
                f[i] = _telemetry[i];
                if (i < 15 && i != FieldThrottleLever && i != FieldAutothrottle && i != FieldFlapsCount &&
                    !(fbw && i is 7 or 13))
                    complete &= _telemetryTimes[i] != 0 && _clock() - _telemetryTimes[i] < 1500;
            }
        }

        var result = new Protocol.Telemetry(
            Seq: seq,
            AirspeedKt: (float)f[0],
            AltitudeFt: (float)f[1],
            HeadingDeg: (float)f[2],
            PitchDeg: (float)f[3],
            BankDeg: (float)f[4],
            VerticalSpeedFpm: (float)f[5],
            GearDown: f[6] > 0.5,
            FlapsIndex: fbw ? engine.Handles.Flaps ?? byte.MaxValue : (int)Math.Round(f[7]),
            AutopilotOn: f[8] > 0.5,
            LinkQuality: 100,
            ThrottlePos: selected == 0 ? (float)Math.Clamp(f[FieldThrottleLever], 0.0, 1.0) : engine.Left,
            SpoilersPos: (float)Math.Clamp(f[FieldSpoilers], 0.0, 1.0),
            AutothrottleOn: selected is AircraftProfile.Asobo or AircraftProfile.Generic ? f[FieldAutothrottle] > 0.5 : engine.Autothrust,
            SystemFlags: (byte)((complete ? 1 : 0)
                | Protocol.SystemApDisconnectSupported | Protocol.SystemThrottleStatus | ThrottleStatus()
                | (f[12] > .5 ? 2 : 0) | ((fbw ? engine.Handles.Parking == 1 : f[13] > .5) ? 4 : 0)
                | (fbw ? Protocol.SystemFbwHandles : 0)),
            Aircraft: selected, EngineFlags: selected != AircraftProfile.Generic && (IsConnected || _eventSink != null) ? engine.Flags : (byte)0,
            ThrottlePos2: engine.Right, N1Left: engine.N1Left, N1Right: engine.N1Right, EngineAgeMs: engine.Age,
            FlapsCount: selected is AircraftProfile.Generic or AircraftProfile.F18 ? (byte)ReadFlapsCount()
                : fbw && !engine.Handles.Flaps.HasValue ? (byte)0 : (byte)5);
        if (fbw) return result with { EngineFlags = (byte)(result.EngineFlags | FbwHandleFlags(input, engine.Handles)) };
        return selected == AircraftProfile.F18 ? AddPanel(result) : result;
    }

    private int ReadFlapsCount()
    {
        lock (_telemetry)
        {
            double count = _telemetry[FieldFlapsCount];
            return _telemetryTimes[FieldFlapsCount] != 0 && _clock() - _telemetryTimes[FieldFlapsCount] < 1500 &&
                double.IsFinite(count) && count >= 2 && count <= 64 && count == Math.Truncate(count) ? (int)count : 0;
        }
    }

    internal void ResetForAircraftLoad()
    {
        Landing?.End();
        ResetFbwHandles();
        // 新飞机已加载，不能把上一架的反推释放轴值或未完成命令写入新飞机。
        lock (_stateLock) { _hasState = false; _pendingRelease = false; }
        Interlocked.Exchange(ref _throttleValidThrough, -1);
        lock (_telemetry) { Array.Clear(_telemetry); Array.Clear(_telemetryTimes); }
        _requireThrottleRelease = true;
        _inReverse = false; _customReverse = false; _braking = false;
        ResetTouchRoutes();
        _steeringWriting = false;
        _steerStatus = 0;
        _steerStarted = 0;
        _yokeWriting = false; _rudderWriting = false; _apDisconnectActive = false; _lastButtons = 0;
        Interlocked.Exchange(ref _aircraftReadyAfter, _clock() + 500);
    }

    private void OnDispatch(IntPtr pData, uint cbData, IntPtr pContext)
    {
        if (pData == IntPtr.Zero || cbData < 12) return;
        uint messageId = (uint)Marshal.ReadInt32(pData, SimConnectApi.RecvOffsetId);
        if (Landing?.Dispatch(pData, cbData, messageId, this) == true) return;
        if (_aircraftTelemetry.Dispatch(pData, cbData, messageId))
        {
            if (messageId == SimConnectApi.RECV_ID_EVENT_FILENAME && cbData >= 284 &&
                (uint)Marshal.ReadInt32(pData, 16) == AircraftTelemetry.LoadedEvent)
                ResetForAircraftLoad();
            return;
        }
        if (messageId == SimConnectApi.RECV_ID_QUIT)
        {
            Landing?.End();
            SimConnectApi.SimConnect_Close(_handle);
            _handle = IntPtr.Zero;
            lock (_stateLock) { _hasState = false; _pendingRelease = false; }
            Interlocked.Exchange(ref _throttleValidThrough, -1);
            _inReverse = false; _braking = false;
            ResetTouchRoutes();
            _steeringWriting = false;
            _steerStatus = 0;
            _steerStarted = 0;
            _customReverse = false; _requireThrottleRelease = true;
            _aircraftTelemetry.Reset();
            ResetFbwHandles();
            _log("模拟器已退出，等待重新连接。");
            return;
        }
        if (messageId == SimConnectApi.RECV_ID_EXCEPTION)
        {
            if (cbData < 20) return;
            _log($"SimConnect 异常代码：{Marshal.ReadInt32(pData, 12)}，发送序号：{Marshal.ReadInt32(pData, 16)}");
            return;
        }
        if ((uint)Marshal.ReadInt32(pData, SimConnectApi.RecvOffsetId)
            != SimConnectApi.RECV_ID_SIMOBJECT_DATA) return;
        if (cbData < 48) return;

        // 按 requestID 分派到对应字段
        uint requestId = (uint)Marshal.ReadInt32(pData, RecvOffsetRequestId);
        int index = (int)(requestId - RequestTelemetry);
        if (index < 0 || index >= TelemetryFieldCount) return;

        double value = BitConverter.Int64BitsToDouble(
            Marshal.ReadInt64(pData, SimConnectApi.RecvOffsetSimObjectData));
        if (!double.IsFinite(value))
        {
            // 机模已明确返回无效数据，不能继续用上一次成功的双杆或 N1 读数。
            if (index is FieldThrottleLever or 26 or 27 or 28)
                lock (_telemetry) _telemetryTimes[index] = 0;
            return;
        }

        lock (_telemetry)
        {
            _telemetry[index] = value;
            _telemetryTimes[index] = _clock();
        }
        Interlocked.Exchange(ref _lastTelemetryMs, Environment.TickCount64);
    }

    private const int RecvOffsetRequestId = 12;

    public void Dispose()
    {
        _cts.Cancel();
        _pumpTask?.GetAwaiter().GetResult();
        Landing?.End();
        try
        {
            if (_handle != IntPtr.Zero)
            {
                ReleaseMomentary();
                SimConnectApi.SimConnect_Close(_handle);
            }
        }
        catch (Exception ex)
        {
            _log($"关闭模拟器连接失败：{ex.Message}");
        }
        _handle = IntPtr.Zero;
        _cts.Dispose();
    }
}

/// <summary>按键位掩码，与手机端 <c>Protocol</c> 的定义一一对应。</summary>
public static class ButtonMask
{
    public const ushort Gear = 1 << 0;
    public const ushort FlapsUp = 1 << 1;
    public const ushort FlapsDown = 1 << 2;
    public const ushort Autopilot = 1 << 3;
    public const ushort ParkingBrake = 1 << 4;
    public const ushort Pause = 1 << 5;
}
