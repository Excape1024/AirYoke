namespace AirYoke.Bridge.Sim;

public sealed partial class SimConnectOutput
{
    private const uint EvRudderSet = 40;
    private uint _rudderEvent = EvRudder;
    private readonly SilentAxis _pedals = new(), _genericWheel = new();

    // No blind alternation: require two different fresh simulator samples
    // spanning a sustained command. Stay on at most one fallback per direction.
    private sealed class SilentAxis
    {
        private int _direction;
        private bool _alternate;
        private long _since, _sample;
        public void Reset() { _since = _sample = _direction = 0; _alternate = false; }

        public bool Alternate(float value, bool silent, long sample, long now)
        {
            if (value == 0) { Reset(); return false; }
            if (_direction != Math.Sign(value)) { Reset(); _direction = Math.Sign(value); }
            if (_alternate) return true;
            if (Math.Abs(value) <= .15f || !silent || sample <= 0)
            {
                _since = _sample = 0;
                return false;
            }
            if (_sample == 0) { _since = now; _sample = sample; }
            if (sample > _sample && now - _since >= 450) _alternate = true;
            return _alternate;
        }
    }

    private void ResetTouchRoutes()
    {
        _pedals.Reset();
        _genericWheel.Reset();
        _rudderWriting = false;
        _rudderEvent = EvRudder;
    }

    private void WriteRudder(float value, long now)
    {
        bool alternate;
        lock (_telemetry)
        {
            alternate = _pedals.Alternate(value,
                Math.Abs(PanelValue(31)) < .01f && Math.Abs(PanelValue(32)) < .01f,
                Math.Min(_telemetryTimes[31], _telemetryTimes[32]), now);
        }
        uint target = alternate ? EvRudderSet : EvRudder;
        if (_rudderWriting && (value == 0 || target != _rudderEvent)) SendAxis(_rudderEvent, 0);
        if (alternate && _rudderEvent != target) _log("方向舵和脚蹬均未响应，切换至 RUDDER_SET。");
        _rudderEvent = target;
        _rudderWriting = value != 0;
        if (_rudderWriting) SendAxis(target, value);
    }

    private void WriteGenericWheel(float value, long now)
    {
        bool alternate;
        lock (_telemetry)
        {
            float ground = PanelValue(25);
            if (ground == 0) value = 0;
            // At rest the model may legitimately hold a wheel stationary.
            // Fail over only if both the steering input and the wheel are silent.
            alternate = _genericWheel.Alternate(value, ground == 1 &&
                Math.Abs(PanelValue(17)) < .01f && Math.Abs(PanelValue(16)) < .1f,
                Math.Min(_telemetryTimes[17], _telemetryTimes[16]), now);
        }
        if (alternate && _steerEvent != EvSteerSet) _log("前轮输入和轮角均未响应，切换至 STEERING_SET。");
        WriteSteering(value, alternate ? EvSteerSet : EvSteering);
    }

    internal string TouchReadback()
    {
        static string Pct(float x) => float.IsFinite(x) ? $"{x:P0}" : "—";
        static string Angle(float x) => float.IsFinite(x) ? $"{x:0.0}°" : "—";
        lock (_telemetry)
            return $"游戏回读：脚蹬 {Pct(PanelValue(32))}  舵面 {Pct(PanelValue(31))}  " +
                $"前轮输入 {Pct(PanelValue(17))}  轮角 {Angle(PanelValue(16))}";
    }
}
