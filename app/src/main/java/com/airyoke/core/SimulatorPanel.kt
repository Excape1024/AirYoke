package com.airyoke.core

import com.airyoke.link.Protocol
import kotlin.math.abs
import kotlin.math.sign

data class GroundProfile(
    val rudderGain: Int = 100, val wheelGain: Int = 100,
    val deadZone: Int = 2, val curve: Int = 20, val route: Int = 0,
) {
    fun map(value: Float, wheel: Boolean): Float {
        if (!value.isFinite()) return 0f
        val dead = deadZone.coerceIn(0, 25) / 100f
        val x = ((abs(value) - dead) / (1f - dead)).coerceIn(0f, 1f)
        val k = curve.coerceIn(0, 100) / 100f
        val gain = (if (wheel) wheelGain else rudderGain).coerceIn(25, 200) / 100f
        return value.sign * ((x + k * (x * x * x - x)) * gain).coerceIn(0f, 1f)
    }
}

/** 操作与反馈分离。同一操作跨包保持编号，用户显式重试才换号。 */
class SimulatorPanel {
    var command = 0
        private set
    var serial = 0
        private set
    private var started = 0L
    private var baseline = 0
    private var initialTrim = 0f
    private var failedUntil = 0L

    fun clear() { command = 0; failedUntil = 0 }
    fun failed(now: Long): Boolean = now < failedUntil
    fun send(now: Long): Int = if (now - started in 0..199) command else 0
    fun request(code: Int, t: Protocol.Telemetry, now: Long): Boolean {
        if (command != 0 || !matches(t)) return false
        val allowed = when (code) {
            in 1..3 -> t.ground == 2 && t.gearNose >= .98f && mode(t.steerLimit) != 0
            4 -> t.ground == 1 && t.gearDown
            5 -> t.ground != 0 && !t.gearDown
            6, 7 -> t.trimPct.isFinite()
            else -> false
        }
        if (!allowed) return false
        command = code
        serial++
        if (serial == 0) serial++
        started = now
        baseline = t.seq
        initialTrim = t.trimPct
        failedUntil = 0
        return true
    }

    fun update(t: Protocol.Telemetry?, now: Long) {
        if (command == 0) return
        if (t == null || !matches(t) || now - started >= 1000) {
            clear()
            failedUntil = now + 3000
            return
        }
        if (t.seq - baseline <= 0 || t.echoTimestampMs - started.toInt() < 0) return
        val done = when (command) {
            in 1..3 -> mode(t.steerLimit) == command
            4 -> !t.gearDown
            5 -> t.gearDown
            6, 7 -> abs(initialTrim - t.trimPct) > .00001f
            else -> false
        }
        if (done) clear()
    }

    companion object {
        fun matches(t: Protocol.Telemetry) = t.aircraft == AircraftType.F18.wireId &&
            t.systemFlags and 1 != 0 && t.engineFlags and Protocol.ENGINE_MODEL_MISMATCH == 0

        fun mode(limit: Float): Int = when {
            !limit.isFinite() || limit < 0f -> 0
            limit < .1f -> 1
            limit < 25f -> 2
            else -> 3
        }

        fun gear(v: Float) = when {
            !v.isFinite() || v !in 0f..1.01f -> "—"
            v <= .02f -> "收"
            v >= .98f -> "放"
            else -> "动"
        }
    }
}
