package com.airyoke.ui

import kotlin.math.abs

/**
 * 画布与安卓原生触摸共用同一套按可用宽高自适应重排的等比坐标系。
 * 单一等比缩放因子保证圆仪表不变形，按实际宽高比自适应扩展有效工作区并消除多余留白。
 */
internal data class CockpitGeometry(val width: Int, val height: Int) {
    data class CapRect(val id: String, val x: Float, val w: Float)
    data class Layout(
        val designW: Float,
        val designH: Float,
        val padX: Float,
        val padTop: Float,
        val padBottom: Float,
        val gap: Float,
        val vGap: Float,
        val capH: Float,
        val barY: Float,
        val cardTop: Float,
        val cardBottom: Float,
        val fullH: Float,
        val topCapsules: List<CapRect>,
        val xTh: Float,
        val wTh: Float,
        val thRailX: Float,
        val thStartY: Float,
        val thEndY: Float,
        val xCtr: Float,
        val wCtr: Float,
        val centerH: Float,
        val rudderY: Float,
        val rudderH: Float,
        val attCx: Float,
        val attCy: Float,
        val attR: Float,
        val trimCy: Float,
        val trimHw: Float,
        val trimHh: Float,
        val trimMinCx: Float,
        val trimPluCx: Float,
        val sideBtnHw: Float,
        val sideBtnHh: Float,
        val nwsCx: Float,
        val gearCx: Float,
        val sideBtnCy: Float,
        val rudRailY: Float,
        val rudStartNormal: Float,
        val rudEndNormal: Float,
        val rudStartF18: Float,
        val rudEndF18: Float,
        val xSp: Float,
        val wSp: Float,
        val spRailX: Float,
        val spStartY: Float,
        val spEndY: Float,
        val spDividerY: Float,
        val spArmCx: Float,
        val spArmCy: Float,
        val spArmHw: Float,
        val spArmHh: Float,
        val xAct: Float,
        val wAct: Float,
        val actCx: Float,
        val actBtnHw: Float,
        val apCy: Float,
        val apHh: Float,
        val brakeCy: Float,
        val brakeHh: Float,
        val parkCy: Float,
        val parkHh: Float,
        val xFl: Float,
        val wFl: Float,
        val flRailX: Float,
        val flStartY: Float,
        val flEndY: Float,
    )

    val designSize = designSizeFor(width, height)
    val designW = designSize.first
    val designH = designSize.second
    val scale = minOf(width / designW, height / designH)
    val left = (width - designW * scale) / 2f
    val top = (height - designH * scale) / 2f
    val layout = computeLayout(designW, designH)

    fun x(pixel: Float) = (pixel - left) / scale
    fun y(pixel: Float) = (pixel - top) / scale

    fun screenX(designX: Float) = left + designX * scale
    fun screenY(designY: Float) = top + designY * scale

    fun hit(x: Float, y: Float, f18: Boolean, trim: Boolean): String? {
        val l = layout
        if (x !in 0f..l.designW || y !in 0f..l.designH) return null

        val barTop = l.barY - l.capH * 0.5f - 3f
        val barBot = l.barY + l.capH * 0.5f + 3f
        if (y in barTop..barBot) {
            for (c in l.topCapsules) {
                if (x in (c.x - 3f)..(c.x + c.w + 3f)) return c.id
            }
            return null
        }

        if (f18 && trim && abs(y - l.trimCy) <= l.trimHh + 3f) {
            if (abs(x - l.trimMinCx) <= l.trimHw + 3f) return "trimMinus"
            if (abs(x - l.trimPluCx) <= l.trimHw + 3f) return "trimPlus"
        }

        if (f18 && abs(y - l.sideBtnCy) <= l.sideBtnHh + 3f) {
            if (abs(x - l.nwsCx) <= l.sideBtnHw + 3f) return "nws"
            if (abs(x - l.gearCx) <= l.sideBtnHw + 3f) return "gear"
        }

        if (x in l.xCtr..(l.xCtr + l.wCtr) && y in l.rudderY..l.cardBottom) {
            return if (!f18 || x in (l.nwsCx + l.sideBtnHw + 4f)..(l.gearCx - l.sideBtnHw - 4f)) "rudder" else null
        }

        if (x in l.xTh..(l.xTh + l.wTh) && y in (l.thStartY - 22f)..l.cardBottom) return "throttle"
        if (x in l.xSp..(l.xSp + l.wSp) && y in (l.spStartY - 22f)..l.spDividerY) return "spoilers"
        if (abs(x - l.spArmCx) <= l.spArmHw + 3f && abs(y - l.spArmCy) <= l.spArmHh + 3f) return "spoilerArm"

        if (abs(x - l.actCx) <= l.actBtnHw + 3f) {
            if (abs(y - l.apCy) <= l.apHh + 3f) return "apDisc"
            if (abs(y - l.brakeCy) <= l.brakeHh + 3f) return "brake"
            if (abs(y - l.parkCy) <= l.parkHh + 3f) return "parking"
        }

        if (x in l.xFl..(l.xFl + l.wFl) && y in (l.flStartY - 22f)..l.cardBottom) return "flaps"
        return null
    }

    /** 纵轴由下向上，反向和卡位继续交给原来的滑轨处理。 */
    fun fraction(id: String, x: Float, y: Float, f18: Boolean): Float {
        val l = layout
        return when (id) {
            "rudder" -> {
                val start = if (f18) l.rudStartF18 else l.rudStartNormal
                val end = if (f18) l.rudEndF18 else l.rudEndNormal
                (x - start) / (end - start)
            }
            "spoilers" -> (l.spEndY - y) / (l.spEndY - l.spStartY)
            "throttle" -> (l.thEndY - y) / (l.thEndY - l.thStartY)
            "flaps" -> (l.flEndY - y) / (l.flEndY - l.flStartY)
            else -> error("未知操纵轴")
        }.coerceIn(0f, 1f)
    }

    companion object {
        private const val BASE_H = 460f
        private const val MIN_W = 874f
        private const val MAX_W = 1095f
        private const val MAX_H = 560f
        private const val SPLIT_AR = MIN_W / BASE_H // 1.90

        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

        fun designSizeFor(width: Int, height: Int): Pair<Float, Float> {
            val w = width.coerceAtLeast(1).toFloat()
            val h = height.coerceAtLeast(1).toFloat()
            val ar = w / h
            return if (ar < SPLIT_AR) {
                val dw = MIN_W
                val dh = minOf(MAX_H, dw / maxOf(ar, MIN_W / MAX_H))
                dw to dh
            } else {
                val dh = BASE_H
                val dw = minOf(MAX_W, dh * ar)
                dw to dh
            }
        }

        fun computeLayout(w: Float, h: Float, hasSecondLine: Boolean = true): Layout {
            val padX = 7f
            val padTop = 6f
            val padBottom = 7f
            val gap = 7f
            val vGap = 7f

            val capH = (h * 0.084f).coerceIn(38f, 42f)
            val barY = padTop + capH * 0.5f
            val cardTop = padTop + capH + 5f
            val cardBottom = h - padBottom
            val fullH = cardBottom - cardTop

            val topGap = 7f
            val tW = ((w - MIN_W) / (1040f - MIN_W)).coerceIn(0f, 1f)
            val wAircraft = lerp(246f, 296f, tW)
            val wYoke = lerp(114f, 136f, tW)
            val wTakeover = lerp(124f, 148f, tW)
            val wCalibrate = lerp(90f, 108f, tW)
            val wSettings = lerp(96f, 114f, tW)

            val xSettings = w - padX - wSettings
            val xCalibrate = xSettings - topGap - wCalibrate
            val xTakeover = xCalibrate - topGap - wTakeover
            val xYoke = xTakeover - topGap - wYoke
            val xAircraft = padX

            val topCapsules = listOf(
                CapRect("aircraft", xAircraft, wAircraft),
                CapRect("yoke", xYoke, wYoke),
                CapRect("takeover", xTakeover, wTakeover),
                CapRect("calibrate", xCalibrate, wCalibrate),
                CapRect("settings", xSettings, wSettings),
            )

            val availW = w - 2f * padX - 4f * gap
            val wTh = (availW * 0.158f).coerceIn(132f, 162f)
            val wSp = (availW * 0.132f).coerceIn(110f, 138f)
            val wAct = (availW * 0.154f).coerceIn(128f, 160f)
            val wFl = (availW * 0.132f).coerceIn(110f, 138f)
            val wCtr = availW - wTh - wSp - wAct - wFl

            val xTh = padX
            val xCtr = xTh + wTh + gap
            val xSp = xCtr + wCtr + gap
            val xAct = xSp + wSp + gap
            val xFl = xAct + wAct + gap

            val rudderH = (fullH * 0.168f).coerceIn(66f, 76f)
            val rudderY = cardBottom - rudderH
            val centerH = fullH - vGap - rudderH

            val thRailX = xTh + wTh * 0.36f
            val thStartY = cardTop + 57f
            val thEndY = cardBottom - 20f

            val flRailX = xFl + wFl * 0.40f
            val flStartY = cardTop + 57f
            val flEndY = cardBottom - 20f

            val spRailX = xSp + wSp * 0.40f
            val spArmCx = xSp + wSp * 0.5f
            val spArmCy = rudderY + rudderH * 0.5f
            val spArmHh = (rudderH * 0.385f).coerceIn(24f, 29f)
            val spArmHw = wSp * 0.5f - 8f
            val spDividerY = rudderY - vGap * 0.5f
            val spStartY = cardTop + 57f
            val spEndY = spDividerY - 19f

            val actCx = xAct + wAct * 0.5f
            val actBtnHw = wAct * 0.5f - 8f
            val parkCy = spArmCy
            val parkHh = spArmHh
            val actTopArea = cardTop + 49f
            val actBotArea = parkCy - parkHh - 9f
            val actSpan = actBotArea - actTopArea
            val actGap = 9f
            val apH = ((actSpan - actGap) * 0.295f).coerceIn(68f, 86f)
            val brakeH = actSpan - actGap - apH
            val apCy = actTopArea + apH * 0.5f
            val apHh = apH * 0.5f
            val brakeCy = actTopArea + apH + actGap + brakeH * 0.5f
            val brakeHh = brakeH * 0.5f

            val attCx = xCtr + wCtr * 0.5f
            val engineY = cardTop + 41f
            val trimCy = cardTop + 31f
            val trimHw = 30f
            val trimHh = 17f
            val trimMinCx = xCtr + 10f + trimHw
            val trimPluCx = xCtr + wCtr - 10f - trimHw
            val chipY = cardTop + centerH - 18f
            // 同步 cockpit.html 的仪表安全边界。行数变化只移动圆面，不影响操纵坐标。
            val attTop = if (hasSecondLine) engineY + 12f else cardTop + 37f
            val attBot = chipY - 16f
            val attCy = (attTop + attBot) * 0.5f
            val attR = minOf(attBot - attTop, wCtr - 12f) * 0.5f

            val rudRailY = rudderY + rudderH * 0.65f
            val sideBtnHw = (wCtr * 0.088f).coerceIn(30f, 36f)
            val sideBtnHh = (rudderH * 0.34f).coerceIn(21f, 26f)
            val nwsCx = xCtr + 9f + sideBtnHw
            val gearCx = xCtr + wCtr - 9f - sideBtnHw
            val sideBtnCy = rudderY + rudderH * 0.5f
            val rudStartNormal = xCtr + 34f
            val rudEndNormal = xCtr + wCtr - 34f
            val rudStartF18 = nwsCx + sideBtnHw + 20f
            val rudEndF18 = gearCx - sideBtnHw - 20f

            return Layout(
                designW = w, designH = h, padX = padX, padTop = padTop, padBottom = padBottom,
                gap = gap, vGap = vGap, capH = capH, barY = barY, cardTop = cardTop,
                cardBottom = cardBottom, fullH = fullH, topCapsules = topCapsules,
                xTh = xTh, wTh = wTh, thRailX = thRailX, thStartY = thStartY, thEndY = thEndY,
                xCtr = xCtr, wCtr = wCtr, centerH = centerH, rudderY = rudderY, rudderH = rudderH,
                attCx = attCx, attCy = attCy, attR = attR, trimCy = trimCy, trimHw = trimHw,
                trimHh = trimHh, trimMinCx = trimMinCx, trimPluCx = trimPluCx,
                sideBtnHw = sideBtnHw, sideBtnHh = sideBtnHh, nwsCx = nwsCx, gearCx = gearCx,
                sideBtnCy = sideBtnCy, rudRailY = rudRailY,
                rudStartNormal = rudStartNormal, rudEndNormal = rudEndNormal,
                rudStartF18 = rudStartF18, rudEndF18 = rudEndF18,
                xSp = xSp, wSp = wSp, spRailX = spRailX, spStartY = spStartY, spEndY = spEndY,
                spDividerY = spDividerY, spArmCx = spArmCx, spArmCy = spArmCy,
                spArmHw = spArmHw, spArmHh = spArmHh,
                xAct = xAct, wAct = wAct, actCx = actCx, actBtnHw = actBtnHw,
                apCy = apCy, apHh = apHh, brakeCy = brakeCy, brakeHh = brakeHh,
                parkCy = parkCy, parkHh = parkHh,
                xFl = xFl, wFl = wFl, flRailX = flRailX, flStartY = flStartY, flEndY = flEndY,
            )
        }

        private val defaultGeometry = CockpitGeometry(960, 460)
        fun hit(x: Float, y: Float, f18: Boolean, trim: Boolean): String? =
            defaultGeometry.hit(x, y, f18, trim)
        fun fraction(id: String, x: Float, y: Float, f18: Boolean): Float =
            defaultGeometry.fraction(id, x, y, f18)
    }
}
