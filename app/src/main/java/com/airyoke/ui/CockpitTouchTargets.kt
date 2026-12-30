package com.airyoke.ui

/**
 * 画布只管外观。将 48dp 转为当前画布的设计单位，尽量在各自的空白区内补足触控面积。
 * 先保留既有按键和整条滑轨的命中规则。扩展区不能跨列、抢走拖动区域或填平操作键间隙。
 */
internal class CockpitTouchTargets(val geometry: CockpitGeometry, val density: Float) {
    private val l = geometry.layout
    private val target = if (density.isFinite() && density > 0f && geometry.scale > 0f)
        48f * density / geometry.scale else 0f

    private data class Area(
        val id: String, val left: Float, val top: Float, val right: Float, val bottom: Float,
    ) {
        fun contains(x: Float, y: Float) = x in left..right && y in top..bottom
    }

    // 单侧空间不足时可向另一侧补足，始终以本控件的安全边界为限。
    private fun area(
        id: String, cx: Float, cy: Float, hw: Float, hh: Float,
        left: Float, top: Float, right: Float, bottom: Float,
    ): Area {
        val w = maxOf(target, 2f * hw).coerceAtMost(right - left)
        val h = maxOf(target, 2f * hh).coerceAtMost(bottom - top)
        val x = maxOf(left, minOf(cx - w / 2f, right - w))
        val y = maxOf(top, minOf(cy - h / 2f, bottom - h))
        return Area(id, x, y, x + w, y + h)
    }

    private val controls = with(l) {
        val top = topCapsules.map { c ->
            area(c.id, c.x + c.w / 2f, barY, c.w / 2f, capH / 2f,
                c.x - 3f, 1f, c.x + c.w + 3f, cardTop - 0.5f)
        }
        // 不向上侵入减速板轨道，也不向下侵入刹车。驻车只能向底边补足。
        top.toTypedArray() + arrayOf(
            area("spoilerArm", spArmCx, spArmCy, spArmHw, spArmHh,
                xSp, rudderY, xSp + wSp, cardBottom),
            area("apDisc", actCx, apCy, actBtnHw, apHh,
                xAct, apCy - apHh - 6f, xAct + wAct, apCy + apHh + 3f),
            area("brake", actCx, brakeCy, actBtnHw, brakeHh,
                xAct, brakeCy - brakeHh - 3f, xAct + wAct, brakeCy + brakeHh + 3f),
            area("parking", actCx, parkCy, actBtnHw, parkHh,
                xAct, parkCy - parkHh - 3f, xAct + wAct, cardBottom),
        )
    }

    private val ground = with(l) {
        arrayOf(
            area("nws", nwsCx, sideBtnCy, sideBtnHw, sideBtnHh,
                xCtr, rudderY, nwsCx + sideBtnHw + 3f, cardBottom),
            area("gear", gearCx, sideBtnCy, sideBtnHw, sideBtnHh,
                gearCx - sideBtnHw - 3f, rudderY, xCtr + wCtr, cardBottom),
        )
    }

    private val trims = with(l) {
        arrayOf(
            area("trimMinus", trimMinCx, trimCy, trimHw, trimHh,
                xCtr, cardTop + 4f, trimMinCx + trimHw + 8f, trimCy + 30f),
            area("trimPlus", trimPluCx, trimCy, trimHw, trimHh,
                trimPluCx - trimHw - 8f, cardTop + 4f, xCtr + wCtr, trimCy + 30f),
        )
    }

    fun hit(x: Float, y: Float, f18: Boolean, trim: Boolean): String? {
        if (geometry.scale <= 0f || x !in 0f..l.designW || y !in 0f..l.designH) return null
        geometry.hit(x, y, f18, trim)?.let { return it }
        for (control in controls) if (control.contains(x, y)) return control.id
        if (f18) {
            for (control in ground) if (control.contains(x, y)) return control.id
            if (trim) for (control in trims) if (control.contains(x, y)) return control.id
        }
        return null
    }
}
