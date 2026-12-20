package com.airyoke.ui.glass

import kotlin.math.max
import kotlin.math.min

/**
 * 二级弹层与下拉菜单的连续形变几何（纯函数，可逐帧单测）：
 * - t=0 精确重合触发按钮的形状、位置与圆角；
 * - t=1 精确落位目标面板/菜单；
 * - 开合两端平滑渐变 shellAlpha，彻底杜绝内容淡出后出现空深色圆角胶囊漂浮残留。
 */
internal data class SheetMorphFrame(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val r: Float,
    val shellAlpha: Float,
    val contentAlpha: Float,
    val innerStrength: Float,
    val finishedClose: Boolean,
)

internal object SheetMorphGeometry {
    fun evaluate(
        t: Float,
        wiggle: Float,
        closing: Boolean,
        menu: Boolean,
        density: Float,
        ax: Float,
        ay: Float,
        aw: Float,
        ah: Float,
        safeLeft: Float,
        safeTop: Float,
        safeRight: Float,
        safeBottom: Float,
        panelWidth: Float,
        panelHeight: Float,
    ): SheetMorphFrame {
        val safeW = max(1f, safeRight - safeLeft)
        val safeH = max(1f, safeBottom - safeTop)
        val dock = if (menu) placeMenu(
            safeLeft + 6f * density,
            safeTop + 5f * density,
            safeRight - 6f * density,
            safeBottom - 5f * density,
            ax,
            ay,
            ay + ah,
            panelWidth,
            panelHeight,
            6f * density,
        ) else null
        val k = dock?.scale ?: minOf(1f, (safeW - 20f * density) / panelWidth, (safeH - 12f * density) / panelHeight).coerceAtLeast(.1f)
        val tw = panelWidth * k
        val th = panelHeight * k
        val tx = dock?.x(tw) ?: (safeLeft + (safeW - tw) * .5f)
        val centerY = safeTop + safeH * .5f + minOf(14f * density, max(0f, (safeH - th) * .5f - 7f * density))
        val ty = dock?.y(th) ?: (centerY - th * .5f).coerceIn(safeTop, max(safeTop, safeBottom - th))

        val f = t.coerceIn(0f, 1f)
        val maxW = max(1f, safeW - 12f * density)
        val maxH = if (dock != null) max(ah, dock.available) else max(1f, safeH - 8f * density)
        val w = ((aw * (1f - t) + tw * t) * (1f + wiggle * .042f)).coerceIn(1f, maxW)
        val h = ((ah * (1f - t) + th * t) * (1f - wiggle * .036f)).coerceIn(1f, maxH)

        // 起点精确锚定触发按钮中心，展开与收回沿同一条连续路径运动。
        val startCx = ax + aw * .5f
        val startCy = ay + ah * .5f
        val targetCx = tx + tw * .5f
        val targetCy = ty + th * .5f
        val cx = startCx * (1f - f) + targetCx * f
        val cy = startCy * (1f - f) + targetCy * f

        // 仅在接近展开态时受安全区边界约束，t→0 时绝不被拉离触发按钮本身位置。
        val rawX = cx - w * .5f
        val rawY = cy - h * .5f
        val clampedX = rawX.coerceIn(safeLeft + 4f * density, max(safeLeft + 4f * density, safeRight - 4f * density - w))
        val clampedY = rawY.coerceIn(safeTop + 2f * density, max(safeTop + 2f * density, safeBottom - 2f * density - h))
        val x = rawX * (1f - f) + clampedX * f
        val y = rawY * (1f - f) + clampedY * f

        val startR = min(aw, ah) * .5f
        val targetR = (if (menu) 24f else 30f) * density
        val r = minOf(w * .5f, h * .5f, startR * (1f - f) + targetR * f)

        val shellAlpha = if (closing) {
            ((f - .03f) / .27f).coerceIn(0f, 1f)
        } else {
            (f / .18f).coerceIn(0f, 1f)
        }
        val contentAlpha = if (closing) {
            ((f - .12f) / .38f).coerceIn(0f, 1f)
        } else {
            ((f - .14f) / .40f).coerceIn(0f, 1f)
        }
        val innerStrength = ((f - .72f) / .24f).coerceIn(0f, 1f)
        val finishedClose = closing && (t <= .015f || shellAlpha <= .01f)
        return SheetMorphFrame(x, y, w, h, r, shellAlpha, contentAlpha, innerStrength, finishedClose)
    }
}
