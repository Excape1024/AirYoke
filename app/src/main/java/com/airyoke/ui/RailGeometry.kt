package com.airyoke.ui

import kotlin.math.ceil

/** 档位密集时只省略部分文字。每道刻度和实际触摸档位仍按机型保留。 */
internal fun scaleStep(count: Int, span: Float, minimum: Float): Int =
    if (count < 2 || span <= 0f) 1 else ceil((count-1)*minimum/span).toInt().coerceAtLeast(1)

internal fun visibleScale(i: Int, last: Int, step: Int) =
    i == 0 || i == last || (i % step == 0 && last-i >= step)
