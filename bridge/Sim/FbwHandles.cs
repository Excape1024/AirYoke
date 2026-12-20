namespace AirYoke.Bridge.Sim;

public sealed partial class SimConnectOutput
{
    private const uint EvFbwParkOn = 41, EvFbwParkOff = 42;

    // 消息泵是唯一写入者。遥测线程读取不可变快照，不能用已收到网络包代替座舱执行确认。
    private sealed record HandleRequest(int Session, int Target, long SentAt,
        bool Retried = false, bool Confirmed = false, bool Blocked = false);
    private volatile HandleRequest? _fbwFlaps, _fbwParking;

    private void ResetFbwHandles()
    {
        _fbwFlaps = null;
        _fbwParking = null;
    }

    private static int? FlapTarget(Protocol.State state) =>
        (state.Buttons & 0x4000) != 0 && (state.Aux >> 10) <= 4 ? state.Aux >> 10 : null;
    private static int? ParkTarget(Protocol.State state) =>
        (state.Buttons & 0x200) != 0 ? (state.Buttons >> 10) & 1 : null;

    private int FbwHandleFlags(Protocol.State state, AircraftTelemetry.Handles handles)
    {
        bool Confirmed(HandleRequest? request, int? goal, int? position) =>
            request is { Confirmed: true } && request.Session == state.Session &&
            request.Target == goal && position == goal;
        int flags = handles.Parking.HasValue ? Protocol.FbwParkingValid : 0;
        if (Confirmed(_fbwFlaps, FlapTarget(state), handles.Flaps)) flags |= Protocol.FbwFlapsConfirmed;
        if (Confirmed(_fbwParking, ParkTarget(state), handles.Parking)) flags |= Protocol.FbwParkingConfirmed;
        return flags;
    }

    private void ApplyFbwHandles(Protocol.State input, AircraftTelemetry.Handles handles, long now)
    {
        _fbwFlaps = UpdateHandle(_fbwFlaps, input.Session, FlapTarget(input), handles.Flaps, handles.FlapsAt, now, true);
        _fbwParking = UpdateHandle(_fbwParking, input.Session, ParkTarget(input), handles.Parking, handles.ParkingAt, now, false);
    }

    private HandleRequest? UpdateHandle(HandleRequest? current, int session, int? goal, int? actual,
        long sampledAt, long now, bool flaps)
    {
        string name = flaps ? "襟翼" : "驻车";
        if (goal is not int target)
        {
            if (current is { Confirmed: false, Blocked: false })
                _log($"A32NX {name}目标 {current.Target} 已停止，未确认，回读 {actual?.ToString() ?? "无效"}");
            return null;
        }
        bool changed = current == null || current.Session != session || current.Target != target;
        if (!changed && current is { Blocked: true }) return current;
        if (actual is not int position)
        {
            // 反馈恢复后不重放在失效期间收到的旧目标，等待手机撤销或改变目标。
            _log($"A32NX {name}手柄不可用，已拒绝目标 {target}");
            return new(session, target, now, Blocked: true);
        }
        if (changed || current == null)
        {
            // 首次或改目标立即提交。快速反向操作时，即便旧回读碰巧相同也须发送最终目标。
            if (flaps)
                Transmit(target switch { 0 => EvFlapsUp, 1 => EvFlaps1, 2 => EvFlaps2, 3 => EvFlaps3, _ => EvFlapsDown });
            else Transmit(EvParkingSet, (uint)target);
            _log($"A32NX {name}目标 {target}，操作前回读 {position}");
            return new(session, target, _clock());
        }
        if (current.Confirmed || sampledAt <= current.SentAt) return current;
        if (position == target)
        {
            _log($"A32NX {name}手柄已确认 {target}，用时 {now - current.SentAt} 毫秒");
            return current with { Confirmed = true };
        }
        // 仅在有新样本且仍未到位时重试一次。禁止使用驻车翻转或襟翼增减，防止延迟时多走一档。
        if (!current.Retried && now - current.SentAt is >= 200 and < 800)
        {
            if (flaps) Transmit(EvFlapsSet, (uint)(target * 4096));
            else Transmit(target == 1 ? EvFbwParkOn : EvFbwParkOff);
            _log($"A32NX {name}回读仍为 {position}，补发一次目标 {target}");
            return current with { Retried = true };
        }
        return current;
    }
}
