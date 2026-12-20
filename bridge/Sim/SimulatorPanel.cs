namespace AirYoke.Bridge.Sim;

/// <summary>仅用于 MSFS 2020 自带机模。所有事件仍由原有的单线程消息泵提交。</summary>
public sealed partial class SimConnectOutput
{
    private const uint EvSteerSet = 34, EvNws = 35, EvGearUp = 36, EvGearDown = 37, EvTrimUp = 38, EvTrimDown = 39;
    private uint _steerEvent = EvSteering;
    private int _commandSession, _commandId, _steerDirection;
    private long _steerStarted, _lastPanelError;
    private volatile byte _steerStatus;
    private bool _fallback, _reported;

    // 专属字段最多保留半秒，缺失字段以非数值传递，不把断流显示成零。
    private float PanelValue(int index)
    {
        lock (_telemetry)
        {
            long at = _telemetryTimes[index];
            return at > 0 && _clock() - at < 500 ? (float)_telemetry[index] : float.NaN;
        }
    }

#if AIRYOKE_CHECKS
    internal bool CanCheckPanel => _aircraftTelemetry.IsF18 && IsConnected && PanelValue(25) == 1 &&
        PanelValue(13) == 1 && Math.Abs(PanelValue(29)) < .1f && PanelValue(18) > .98f;
    internal float CheckPedal => PanelValue(32);
    internal Protocol.Telemetry PanelSnapshot() => AddPanel(BuildTelemetry(0));
#endif

    internal string ReadSteeringSummary() =>
        $"动画 {PanelValue(16):F2} 中轮 {PanelValue(30):F2} 转向输入 {PanelValue(17):F2} 方向 {PanelValue(31):F2} 脚蹬 {PanelValue(32):F2}";

    internal string ReadPanelSummary()
    {
        var panel = AddPanel(BuildTelemetry(0));
        return $"机型匹配 {_aircraftTelemetry.IsF18}，基础就绪 {(panel.SystemFlags & 1) != 0}，地面标志 {panel.Ground}，" +
            $"前轮限制 {panel.SteerLimit:F1}，前轮角 {panel.WheelAngle:F1}，输入 {panel.SteerInput:F2}，起落架 {panel.GearNose:F2}/{panel.GearLeft:F2}/{panel.GearRight:F2}，" +
            $"杆位与转速有效位 {panel.EngineFlags}，配平 {panel.TrimPct:F3}，马赫 {panel.Mach:F2}，迎角 {panel.Aoa:F1}，过载 {panel.LoadG:F1}";
    }

    internal void TestPanelValue(int index, double value)
    {
        lock (_telemetry) { _telemetry[index] = value; _telemetryTimes[index] = _clock(); }
    }

    private bool F18LeversReady() =>
        PanelValue(FieldThrottleLever) is >= 0 and <= 1.01f && PanelValue(26) is >= 0 and <= 1.01f;

    private Protocol.Telemetry AddPanel(Protocol.Telemetry t)
    {
        if (!_aircraftTelemetry.IsF18) return t with { EngineFlags = 16, EngineAgeMs = ushort.MaxValue };
        lock (_telemetry)
        {
            bool levers = F18LeversReady();
            bool engines = PanelValue(27) is >= 0 and <= 120 && PanelValue(28) is >= 0 and <= 120;
            long at = levers ? Math.Min(_telemetryTimes[FieldThrottleLever], _telemetryTimes[26]) : long.MaxValue;
            if (engines) at = Math.Min(at, Math.Min(_telemetryTimes[27], _telemetryTimes[28]));
            return t with
            {
                EngineFlags = (byte)((levers ? 5 : 0) | (engines ? 2 : 0)),
                EngineAgeMs = at == long.MaxValue ? ushort.MaxValue : (ushort)Math.Clamp(_clock() - at, 0, 65535),
                ThrottlePos = levers ? Math.Min(1f, PanelValue(FieldThrottleLever)) : 0,
                ThrottlePos2 = levers ? Math.Min(1f, PanelValue(26)) : 0,
                N1Left = engines ? PanelValue(27) : 0, N1Right = engines ? PanelValue(28) : 0,
                SteerLimit = PanelValue(15), WheelAngle = PanelValue(16), SteerInput = PanelValue(17),
                GearNose = PanelValue(18), GearLeft = PanelValue(19), GearRight = PanelValue(20),
                Mach = PanelValue(21), Aoa = PanelValue(22), LoadG = PanelValue(23), TrimPct = PanelValue(24),
                Ground = PanelValue(25) switch { 0 => 1, 1 => 2, _ => 0 },
                SteeringStatus = _steerStatus
            };
        }
    }

    private void ApplyPanel(in Protocol.State s)
    {
        // 触摸请求可跨多个包重发，但同一会话的同一操作只能触发一次。
        if (s.Command == 0 || s.CommandId == 0 ||
            (_commandSession == s.Session && unchecked(s.CommandId - _commandId) <= 0)) return;
        _commandId = s.CommandId;
        _commandSession = s.Session;
        float ground = PanelValue(25);
        switch (s.Command)
        {
            case 1 or 2 or 3 when ground == 1 && PanelValue(18) >= .98f && float.IsFinite(PanelValue(15)):
                // 目标值来自本机游戏模型的三个显示档，重复请求不会反向切换。
                uint limit = s.Command switch { 1 => 0u, 2 => 2048u, _ => 6827u };
                Transmit(EvNws, limit);
                _log($"模拟器前轮模式请求 {s.Command}，等待游戏回读");
                break;
            case 4 when ground == 0 && PanelValue(6) == 1: Transmit(EvGearUp); break;
            case 5 when ground is 0 or 1 && PanelValue(6) == 0: Transmit(EvGearDown); break;
            case 6 when float.IsFinite(PanelValue(24)): Transmit(EvTrimUp); break;
            case 7 when float.IsFinite(PanelValue(24)): Transmit(EvTrimDown); break;
            default: _log($"指令 {s.Command} 未提交，检查游戏状态和回读时效"); break;
        }
    }

    private void WriteSteering(float value, uint target)
    {
        if (_steeringWriting && (target != _steerEvent || value == 0))
        {
            Transmit(_steerEvent, 0);
            _steeringWriting = false;
        }
        if (value == 0)
        {
            _steerStarted = 0;
            _steerStatus = 0;
            _fallback = _reported = false;
            return;
        }
        _steerEvent = target;
        _steeringWriting = true;
        if (target == EvSteering) SendSteering(value);
        else SendAxis(EvSteerSet, value);
    }

    private void ApplySteering(in Protocol.State s, float value, long now)
    {
        float limit = PanelValue(15), actual = PanelValue(16);
        _genericWheel.Reset();
        if (!s.ManualAxesReady || value == 0 || PanelValue(25) != 1 || !(limit > .1f) || s.SteeringMode >= 3)
        {
            WriteSteering(0, _steerEvent);
            return;
        }
        if (_steerStarted == 0 || _steerDirection != Math.Sign(value))
        {
            _steerStarted = now;
            _steerDirection = Math.Sign(value);
            _fallback = _reported = false;
        }
        // 只有游戏确实持续回报零转角且在滑行时才尝试备用事件。每次拖动最多切换一次。
        bool stationaryWheel = Math.Abs(value) > .15f && Math.Abs(actual) < .1f && PanelValue(29) > .2f;
        if (!stationaryWheel) _steerStarted = now;
        if (s.SteeringMode == 0 && !_fallback && stationaryWheel && now - _steerStarted >= 450)
        {
            _fallback = true;
            _log($"前轮未响应，改用独立轴。目标 {value:F2}，输入 {PanelValue(17):F2}，转角 {actual:F1}°");
        }
        bool axis = s.SteeringMode == 2 || (s.SteeringMode == 0 && _fallback);
        _steerStatus = (byte)(axis ? 2 : 1);
        // 仅此模拟器机模：对照试验中两种转向事件的游戏输入回读都与事件参数反号。
        // 与脚蹬回读对齐，其它通用机型仍采用原来的独立轴符号。
        WriteSteering(-value, axis ? EvSteering : EvSteerSet);
        if (_steerStatus != 4 && PanelValue(29) is >= 0 and <= .2f && Math.Abs(actual) < .1f)
            _steerStatus = 5;
        if (stationaryWheel && now - _steerStarted >= 1000)
        {
            _steerStatus = 3;
            if (!_reported) _log($"转向未生效。目标 {value:F2}，输入 {PanelValue(17):F2}，限制 {limit:F1}°，实际 {actual:F1}°");
            _reported = true;
        }
    }
}
