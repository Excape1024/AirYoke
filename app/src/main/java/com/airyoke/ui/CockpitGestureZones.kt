package com.airyoke.ui

import kotlin.math.roundToInt

/** WebView 局部像素坐标。只请求可让出的系统手势带与实际操纵区的交集。 */
internal data class GestureZone(val left: Int, val top: Int, val right: Int, val bottom: Int)

internal data class CockpitGestureZones(
    val system: SafePadding,
    val mandatory: SafePadding,
) {
    fun forRails(
        g: CockpitGeometry, density: Float, padding: SafePadding,
        throttle: Float?, flaps: Float?, rudder: Boolean, f18: Boolean,
    ): List<GestureZone> {
        if (g.width <= 0 || g.height <= 0 || density <= 0f) return emptyList()
        val zones = ArrayList<GestureZone>(3)
        val l = g.layout
        fun x(v: Float) = g.screenX(v).roundToInt()
        fun y(v: Float) = g.screenY(v).roundToInt()
        val left = (mandatory.left - padding.left).coerceAtLeast(0)
        val top = (mandatory.top - padding.top).coerceAtLeast(0)
        val right = g.width - (mandatory.right - padding.right).coerceAtLeast(0)
        val bottom = g.height - (mandatory.bottom - padding.bottom).coerceAtLeast(0)

        // Android 每侧通常最多允许 200dp。优先保护当前手柄附近，轨道两端可到达。
        fun rail(x1: Int, x2: Int, start: Float, end: Float, fraction: Float?) {
            if (fraction == null || !fraction.isFinite() || x2 <= x1) return
            val minY = maxOf(y(start - 22f), top)
            val maxY = minOf(y(l.cardBottom), bottom)
            val span = minOf((200f * density).toInt(), maxY - minY)
            if (span <= 0) return
            val center = y(end - (end - start) * fraction.coerceIn(0f, 1f))
            // 分段移动，避免滑轨每变化一个像素就触发一次系统手势注册。
            val step = maxOf(1, (16f * density).roundToInt())
            val y1 = ((center + step / 2) / step * step - span / 2).coerceIn(minY, maxY - span)
            zones += GestureZone(x1, y1, x2, y1 + span)
        }
        rail(maxOf(left, x(l.xTh)), minOf(x(l.xTh + l.wTh), system.left - padding.left, right),
            l.thStartY, l.thEndY, throttle)
        rail(maxOf(x(l.xFl), g.width - system.right + padding.right, left), minOf(x(l.xFl + l.wFl), right),
            l.flStartY, l.flEndY, flaps)

        // Home 等强制手势留给系统。F18 排除方向舵两旁的前轮转向和起落架键。
        val x1 = maxOf(left, x(if (f18) l.nwsCx + l.sideBtnHw + 4f else l.xCtr))
        val x2 = minOf(right, x(if (f18) l.gearCx - l.sideBtnHw - 4f else l.xCtr + l.wCtr))
        val y1 = maxOf(top, y(l.rudderY), g.height - system.bottom + padding.bottom)
        val y2 = minOf(bottom, y(l.cardBottom))
        if (rudder && x2 > x1 && y2 > y1) zones += GestureZone(x1, y1, x2, y2)
        return zones
    }
}
