namespace AirYoke.Bridge.Sim;

// 手机目标与飞机实测值分开。缺失的目标留空，不能把交还、断流画成回中。
internal readonly record struct PhoneSample(byte? Profile, double? Elevator, double? Aileron,
    double? Rudder, double? Throttle, bool? Brake, byte Channel = 0, int Generation = 0,
    int? Seq = null, int? Age = null)
{
    internal static PhoneSample Read(in Protocol.State s, long elapsed)
    {
        if (s.Session == 0 || elapsed < 0 || elapsed + s.ControlAgeMs > Protocol.ControlLimitMs ||
            (s.Flags & (Protocol.FlagLinkProbe | Protocol.FlagRelease)) != 0 || s.Aircraft > AircraftProfile.F18)
            return default;
        bool yoke = s.Calibrated && (s.Flags & Protocol.FlagYokeEnabled) != 0 &&
            elapsed + s.SampleAgeMs <= Protocol.SampleLimitMs;
        return new(s.Aircraft, yoke ? s.ElevatorNorm * 100 : null, yoke ? s.AileronNorm * 100 : null,
            s.ManualAxesReady ? s.RudderNorm * 100 : null, s.ThrottleEngaged ? s.ThrottleNorm * 100 : null,
            (s.Buttons & 0x100) != 0, Seq: s.Seq, Age: (int)elapsed + s.ControlAgeMs);
    }
}

internal readonly record struct LandingFrame(long Ms, bool Ground, double AglFt, double AltitudeFt, double VerticalFpm,
    double IasKt, double GroundKt, double PitchUp, double BankRight, double LoadG, PhoneSample Phone);

internal sealed record LandingClip(DateTimeOffset Time, LandingFrame[] Frames, int Touch, bool Interrupted)
{
    internal long Offset(int i) => Frames[i].Ms - Frames[Touch].Ms;
}

/// <summary>仅在 SimConnect 消息泵上使用。保留有限的进近窗口，确认接地后再记录滑跑。</summary>
internal sealed class LandingRecorder(Action<LandingClip> submit)
{
    internal const int BeforeMs = 20_000, AfterMs = 8_000, ConfirmMs = 40, MaxGapMs = 250;
    private const int MaxFrames = 8192;
    private readonly Queue<LandingFrame> _history = new(2048);
    private LandingFrame _last;
    private int _touch = -1;
    private long _touchAt;
    private DateTimeOffset _touchTime;
    private bool _eligible, _confirmed;

    // 切机、暂停、退出或样本中断：绝不跨段拼接。已确认的接地可保存为不完整记录。
    internal void End()
    {
        if (_confirmed) submit(new(_touchTime, _history.ToArray(), _touch, true));
        Clear();
    }

    private void Clear()
    {
        _history.Clear();
        _touch = -1;
        _confirmed = false;
    }

    internal void Record(in LandingFrame frame)
    {
        if (_history.Count > 0)
        {
            long dt = frame.Ms - _last.Ms;
            // 使用海拔判断位置突变，避免把地形高差误判为移机。
            if (dt < 0 || dt > MaxGapMs || _history.Count >= MaxFrames ||
                Math.Abs(frame.AltitudeFt - _last.AltitudeFt) > 40 + dt * .25)
                End();
            // 高帧率下限制常规采样，但保留每个空地边沿。
            else if (dt < 4 && frame.Ground == _last.Ground)
                return;
        }

        if (!_confirmed)
        {
            if (!frame.Ground) _touch = -1;
            if (_touch < 0)
            {
                while (_history.Count > 0 && frame.Ms - _history.Peek().Ms > BeforeMs) _history.Dequeue();
                if (frame.Ground)
                {
                    if (_history.Count == 0) return;
                    _eligible = Approach(frame);
                    _touch = _history.Count;
                    _touchAt = frame.Ms;
                    _touchTime = DateTimeOffset.UtcNow;
                }
            }
        }

        _history.Enqueue(frame);
        _last = frame;
        if (_touch < 0) return;
        if (!_confirmed && frame.Ms - _touchAt >= ConfirmMs)
        {
            // 短暂的地面脉冲不清空尚未满五秒的进近。
            if (!_eligible) { Clear(); return; }
            _confirmed = true;
        }
        if (frame.Ms - _touchAt < AfterMs) return;

        submit(new(_touchTime, _history.ToArray(), _touch, false));
        Clear();
    }

    private bool Approach(in LandingFrame ground)
    {
        // 相对接地时的高度比较，避免把大型飞机重心离地高度当成轮高。
        if (ground.Ms - _history.Peek().Ms < 5000 || ground.GroundKt < 20 || ground.AglFt > 60)
            return false;
        bool above = false, phone = false, descending = false;
        foreach (var f in _history)
        {
            above |= f.AglFt >= ground.AglFt + 20;
            phone |= f.Phone.Profile.HasValue;
            descending |= ground.Ms - f.Ms <= 2000 && f.VerticalFpm < -30;
        }
        return above && phone && descending;
    }
}
