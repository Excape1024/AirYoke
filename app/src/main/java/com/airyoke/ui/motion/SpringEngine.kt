package com.airyoke.ui.motion

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tanh

/** 所有数值仅供绘制。步长上限为四毫秒，长时间挂起后不补算历史动画。 */
internal class Spring(var x: Float = 0f) {
    var velocity = 0f
    var target = x
    val moving get() = x != target || velocity != 0f
    fun snap(value: Float) { target = value; x = value; velocity = 0f }
    fun step(seconds: Float, stiffness: Float, ratio: Float, lockClose: Boolean = false): Float {
        if (!moving) return x
        val damping = 2f * ratio * sqrt(stiffness)
        var left = seconds.coerceIn(0f, .064f)
        while (left > 0) {
            val dt = minOf(left,.004f)
            velocity += (stiffness * (target - x) - damping * velocity) * dt
            x += velocity * dt
            left -= dt
            if (lockClose && target == 0f && x <= .008f) { snap(0f); break }
        }
        if (abs(x-target) < .0008f && abs(velocity) < .009f) snap(target)
        return x
    }
}

/**
 * 与座舱画布同源的液态果冻速度形变：沿运动方向伸长，减速或反向时先压扁，再弹性回弹到静止轮廓。
 * 速度单位为设计像素/秒（dp/s），输出夹紧在 [0.82, 1.38]。
 */
internal class JellyShape {
    private val scale = Spring(1f)
    private var lastSpeed = 0f
    val value get() = scale.x.coerceIn(.82f, 1.38f)
    val moving get() = scale.moving || abs(lastSpeed) > 1f
    fun snap() { scale.snap(1f); lastSpeed = 0f }
    fun kick(impulse: Float) { scale.velocity += impulse }
    fun step(seconds: Float, speedDpPerSec: Float): Float {
        val last = abs(lastSpeed)
        val next = abs(speedDpPerSec)
        val braking = if (lastSpeed * speedDpPerSec < 0f) last else (last - next).coerceAtLeast(0f)
        if (braking > 0f) scale.velocity -= min(braking, 900f) * .006f
        scale.target = 1f + .34f * tanh(next / 520f)
        lastSpeed = speedDpPerSec
        return scale.step(seconds, 510f, .48f).coerceIn(.82f, 1.38f)
    }
}

/**
 * 横竖液态滑块统一物理内核（与 cockpit.html SliderSpring / JellyLensState 参数 1:1 同步）：
 * - 拖动跟手：k=1580, ratio=0.78；放手/跳转回弹：k=240.25, ratio=0.79；
 * - 端点橡胶过冲：rubberBand(over, 0.035)；
 * - <=4ms 子步内联合积分位置与 JellyShape，确保快拉拉伸、急停/反向压扁与放手回弹完全一致。
 */
internal class LiquidSliderPhysics(initial: Float = 0f) {
    data class Deformed(val hw: Float, val hh: Float, val lift: Float, val stretch: Float)

    var pos = initial
        private set
    var velocity = 0f
        private set
    var dragging = false
    var finger = initial
        private set
    var target = initial
    val lift = Spring()
    val shape = JellyShape()
    var stretch = 1f
        private set

    val moving get() = dragging || pos != target || velocity != 0f || lift.moving || shape.moving

    fun snap(v: Float) {
        pos = v; target = v; finger = v; velocity = 0f
        shape.snap(); stretch = 1f
    }

    fun setFingerRaw(raw: Float, minVal: Float = 0f, maxVal: Float = 1f) {
        finger = overshoot(raw, minVal, maxVal)
    }

    fun impulse(deltaDp: Float) {
        shape.kick(min(abs(deltaDp) * .068f, 3.8f))
    }

    fun squash(amount: Float) {
        shape.kick(-min(abs(amount), 2.4f))
    }

    fun step(
        seconds: Float,
        spanDp: Float,
        releaseStiffness: Float = 240.25f,
        releaseRatio: Float = .79f,
        dragStiffness: Float = 1580f,
        dragRatio: Float = .78f,
        keepLift: Boolean = false,
    ): Float {
        val dtTotal = seconds.coerceIn(0f, .064f)
        val goal = if (dragging) finger else target
        if (dragging || pos != goal || velocity != 0f || shape.moving) {
            val steps = ceil(dtTotal / .004f).toInt().coerceAtLeast(1)
            val h = dtTotal / steps
            val k = if (dragging) dragStiffness else releaseStiffness
            val c = 2f * (if (dragging) dragRatio else releaseRatio) * sqrt(k)
            for (i in 0 until steps) {
                velocity += (k * (goal - pos) - c * velocity) * h
                pos += velocity * h
                stretch = shape.step(h, velocity * spanDp)
            }
            if (!dragging && abs(goal - pos) < .0004f && abs(velocity) < .002f) {
                pos = goal; velocity = 0f
            }
        }
        val speedDp = abs(velocity * spanDp)
        val autoLift = keepLift || (!dragging && (abs(goal - pos) > .06f || speedDp > 110f))
        lift.target = if (dragging) 1f else if (autoLift) .92f else 0f
        lift.step(dtTotal, 600f, .898f)
        return pos
    }

    fun deform(baseHw: Float, baseHh: Float, vertical: Boolean): Deformed {
        val f = lift.x.coerceIn(0f, 1.25f)
        val s = stretch.coerceIn(.80f, 1.38f)
        val invS = 1f / s.pow(1.07f)
        val growAlong = 1f + .38f * f
        val growCross = 1f + .32f * f
        return if (vertical) {
            Deformed(baseHw * growCross * invS, baseHh * growAlong * s, f, s)
        } else {
            Deformed(baseHw * growAlong * s, baseHh * growCross * invS, f, s)
        }
    }

    companion object {
        const val OVERSHOOT_LIMIT = .035f
        fun rubberBand(over: Float, limit: Float = OVERSHOOT_LIMIT): Float {
            if (limit <= 0f || over == 0f) return 0f
            return limit * (1f - 1f / (abs(over) * .55f / limit + 1f)) * sign(over)
        }
        fun overshoot(raw: Float, minVal: Float = 0f, maxVal: Float = 1f, limit: Float = OVERSHOOT_LIMIT): Float = when {
            raw < minVal -> minVal + rubberBand(raw - minVal, limit)
            raw > maxVal -> maxVal + rubberBand(raw - maxVal, limit)
            else -> raw
        }
    }
}

internal class FrameStep {
    private var last = 0L
    fun next(now: Long = System.nanoTime()): Float {
        val dt = now - last
        last = now
        return if (dt !in 1..80_000_000L) 1f/60f else dt / 1e9f
    }
}
