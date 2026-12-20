package com.airyoke.ui.glass

/** 安全区和按钮均使用窗口内像素，按钮已包含外层面板的缩放。 */
internal data class MenuPlacement(
    val left: Float, val edge: Float, val scale: Float, val above: Boolean,
    val available: Float, val right: Float
) {
    fun x(w: Float) = minOf(left,right-w)
    fun y(h: Float) = if (above) edge-h else edge
}

internal fun placeMenu(
    left: Float, top: Float, right: Float, bottom: Float,
    anchorLeft: Float, anchorTop: Float, anchorBottom: Float,
    panelWidth: Float, panelHeight: Float, gap: Float
): MenuPlacement {
    val below = bottom-anchorBottom-gap
    val aboveSpace = anchorTop-top-gap
    val widthFit = minOf(1f,(right-left).coerceAtLeast(1f)/panelWidth)
    val above = below < panelHeight*widthFit && aboveSpace > below
    val room = (if (above) aboveSpace else below).coerceAtLeast(1f)
    val scale = minOf(widthFit,room/panelHeight)
    return MenuPlacement(anchorLeft.coerceIn(left,maxOf(left,right-panelWidth*scale)),
        if (above) anchorTop-gap else anchorBottom+gap,scale,above,room,right)
}
