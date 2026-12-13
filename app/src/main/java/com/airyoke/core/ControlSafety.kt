package com.airyoke.core

import com.airyoke.link.Protocol
import kotlin.math.abs

/** 同步在主线程使用。每个操作独立计时，允许拖动时覆盖旧目标。 */
class AuxiliaryRequest<T>(val label: String, private val matches: (T, T) -> Boolean = { a, b -> a == b }) {
    private var target: T? = null
    private var baseline = 0
    private var started = 0L
    private val deadline get() = started + 800
    private var failedUntil = 0L

    fun request(value: T, now: Long, seq: Int) {
        target = value
        baseline = seq
        started = now
        failedUntil = 0
    }

    fun update(now: Long, seq: Int?, actual: T?, echoMs: Int, confirmed: Boolean = true) {
        val goal = target ?: return
        if (seq == null || actual == null || now >= deadline) {
            target = null
            failedUntil = now + 3000
        } else if (confirmed && seq - baseline > 0 && echoMs - started.toInt() >= 0 && matches(goal, actual)) {
            // 时间戳由手机写入并由桥接原样返回，用差值判断，支持 Int 回绕。
            // ACK 只证明桥接收到过本次操作之后的包，仍须核对目标值。
            cancel()
        }
    }

    fun outgoing(now: Long): T? = target?.takeIf { now < deadline }
    val waiting get() = target != null
    fun failed(now: Long) = now < failedUntil
    fun cancel() { target = null; failedUntil = 0 }
}

/** A32NX 只使用座舱手柄。老桥接的通用索引和驻车指示不能用于显示或确认。 */
data class FbwHandles(
    val flaps: Int? = null, val parking: Boolean? = null,
    val flapsConfirmed: Boolean = false, val parkingConfirmed: Boolean = false,
) {
    companion object {
        fun read(t: Protocol.Telemetry?, elapsedMs: Long): FbwHandles {
            if (t == null || elapsedMs !in 0L..499L || t.aircraft != AircraftType.FLYBYWIRE.wireId ||
                t.systemFlags and 1 == 0 || t.systemFlags and Protocol.SYSTEM_FBW_HANDLES == 0 ||
                t.engineFlags and Protocol.ENGINE_MODEL_MISMATCH != 0) return FbwHandles()
            val flaps = t.flapsIndex.takeIf { t.flapsCount == 5 && it in 0..4 }
            val parking = (t.systemFlags and 4 != 0).takeIf { t.engineFlags and Protocol.FBW_PARKING_VALID != 0 }
            return FbwHandles(flaps, parking,
                flaps != null && t.engineFlags and Protocol.FBW_FLAPS_CONFIRMED != 0,
                parking != null && t.engineFlags and Protocol.FBW_PARKING_CONFIRMED != 0)
        }
    }
}

/** 只承认本轮触摸的纵向拖动。按下、轻点和取消不提交推力。 */
class ThrottleDrag(private val slop: Float) {
    private var origin: Float? = null
    private var dragged = false
    fun begin(position: Float) { origin = position; dragged = false }
    fun move(position: Float): Boolean {
        val start = origin ?: return false
        if (abs(position - start) > slop) dragged = true
        return dragged
    }
    fun reset() { origin = null; dragged = false }
}

/** 只有支持状态扩展的桥接才能确认写入。旧桥接仍可用，但显示为未核实。 */
class ThrottleMonitor {
    enum class State { IDLE, PENDING, WRITING, UNVERIFIED, STOPPED }
    private var since: Long? = null
    private var baseline = 0
    private var confirmed = false

    fun reset() { since = null; confirmed = false }
    fun update(now: Long, requested: Boolean, feedback: Protocol.Telemetry?): State {
        if (!requested) { reset(); return State.IDLE }
        val flags = feedback?.systemFlags ?: return State.STOPPED
        if (flags and Protocol.SYSTEM_THROTTLE_STATUS == 0) return State.UNVERIFIED
        if (flags and Protocol.SYSTEM_THROTTLE_REARM != 0) return State.STOPPED
        if (since == null) { since = now; baseline = feedback.seq }
        val start = checkNotNull(since)
        if (feedback.seq - baseline > 0 && feedback.echoTimestampMs - start.toInt() >= 0 &&
            flags and Protocol.SYSTEM_THROTTLE_WRITING != 0) {
            confirmed = true
            return State.WRITING
        }
        return if (confirmed || now - start >= 500) State.STOPPED else State.PENDING
    }
}

/** UI 停顿期间发送线程可能已经发出释放包，恢复后必须先提交未接管状态。 */
class ControlContinuity {
    private var previous: Long? = null
    private var lastEpoch: Int? = null
    fun interrupted(now: Long, epoch: Int): Boolean {
        val old = previous
        val reset = lastEpoch != epoch || old != null && now - old > Protocol.CONTROL_LIMIT_MS
        lastEpoch = epoch
        previous = now
        return reset
    }
}
