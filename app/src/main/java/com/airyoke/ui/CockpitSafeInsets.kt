package com.airyoke.ui

internal data class SafePadding(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object {
        val ZERO = SafePadding(0, 0, 0, 0)
    }
}

/**
 * 计算横屏沉浸驾驶舱的原生安全区内边距：
 * - 始终保留物理屏幕挖孔（displayCutout，忽略可见性），绝不删除挖孔避让；
 * - 左右与底部继续避让可见的系统可点导航栏（三键导航等），手势条不挤占主界面；
 * - 非分屏沉浸全屏下，顶部不将瞬态或已隐藏的状态栏高度当成永久顶边距，仅保留实际顶部挖孔。
 */
internal object CockpitSafeInsets {
    fun compute(
        cutoutLeft: Int,
        cutoutTop: Int,
        cutoutRight: Int,
        cutoutBottom: Int,
        tappableLeft: Int,
        tappableTop: Int,
        tappableRight: Int,
        tappableBottom: Int,
        statusTop: Int,
        inMultiWindow: Boolean,
    ): SafePadding {
        val nonStatusTappableTop = if (inMultiWindow) tappableTop else maxOf(0, tappableTop - statusTop)
        return SafePadding(
            left = maxOf(cutoutLeft, tappableLeft),
            top = maxOf(cutoutTop, nonStatusTappableTop),
            right = maxOf(cutoutRight, tappableRight),
            bottom = maxOf(cutoutBottom, tappableBottom),
        )
    }
}
