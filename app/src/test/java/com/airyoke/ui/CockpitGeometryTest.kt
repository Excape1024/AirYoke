package com.airyoke.ui

import org.junit.Assert.*
import org.junit.Test

class CockpitGeometryTest {
    private val defaultG = CockpitGeometry(960, 460)
    private fun hit(x: Float, y: Float, f18: Boolean = false, trim: Boolean = false, g: CockpitGeometry = defaultG) =
        g.hit(x, y, f18, trim)
    private fun axis(id: String, x: Float, y: Float, f18: Boolean = false, g: CockpitGeometry = defaultG) =
        g.fraction(id, x, y, f18)

    @Test fun adaptiveFillAcrossCommonLandscapeRatiosWithoutStretching() {
        val cases = listOf(
            Triple(2048, 945, 96),
            Triple(1920, 1080, 0),
            Triple(2400, 1080, 96),
            Triple(2520, 1080, 108),
            Triple(1280, 591, 52),
            Triple(3120, 1440, 128),
        )
        for ((w, h, leftCutout) in cases) {
            val usableW = w - leftCutout
            val g = CockpitGeometry(usableW, h)
            val l = g.layout
            // 常见横屏比例零黑边，严格等比（圆形姿态球不变形）
            assertEquals("left letterbox w=$w h=$h", 0f, g.left, .5f)
            assertEquals("top letterbox w=$w h=$h", 0f, g.top, .5f)
            val attW = g.screenX(l.attCx + l.attR) - g.screenX(l.attCx - l.attR)
            val attH = g.screenY(l.attCy + l.attR) - g.screenY(l.attCy - l.attR)
            assertEquals("attitude circle w=$w h=$h", attW, attH, .01f)
            // 可用区水平与垂直覆盖均超过 95%
            val uiW = g.screenX(l.xFl + l.wFl) - g.screenX(l.xTh)
            val uiH = g.screenY(l.cardBottom) - g.screenY(l.barY - l.capH * .5f)
            assertTrue("uiW/usableW=${uiW / usableW}", uiW / usableW >= .97f)
            assertTrue("uiH/h=${uiH / h}", uiH / h >= .96f)
            // 姿态球直径相对旧版（38%）明显放大至 >= 48% 可用高度
            assertTrue("attH/h=${attH / h}", attH / h >= .48f)
            assertTrue(g.screenX(l.xTh) > 0f && g.screenY(l.barY - l.capH * .5f) > 0f)
        }
    }

    @Test fun safeInsetsPreserveCutoutAndNavBarWhileEliminatingTopStatusLeak() {
        // 实机 2048x945：左侧 96px 挖孔 + 沉浸态下残留的 72px 状态栏 tappableTop
        val fullscreen = CockpitSafeInsets.compute(
            cutoutLeft = 96, cutoutTop = 0, cutoutRight = 0, cutoutBottom = 0,
            tappableLeft = 0, tappableTop = 72, tappableRight = 0, tappableBottom = 0,
            statusTop = 72, inMultiWindow = false,
        )
        assertEquals(SafePadding(96, 0, 0, 0), fullscreen)
        // 三键导航在右侧 + 左侧挖孔：两者均保留避让
        val threeButton = CockpitSafeInsets.compute(
            cutoutLeft = 96, cutoutTop = 0, cutoutRight = 0, cutoutBottom = 0,
            tappableLeft = 0, tappableTop = 72, tappableRight = 126, tappableBottom = 0,
            statusTop = 72, inMultiWindow = false,
        )
        assertEquals(SafePadding(96, 0, 126, 0), threeButton)
        // 顶部存在物理挖孔时仍保留顶部避让
        val topCutout = CockpitSafeInsets.compute(
            cutoutLeft = 0, cutoutTop = 44, cutoutRight = 0, cutoutBottom = 0,
            tappableLeft = 0, tappableTop = 72, tappableRight = 0, tappableBottom = 0,
            statusTop = 72, inMultiWindow = false,
        )
        assertEquals(SafePadding(0, 44, 0, 0), topCutout)
        // 分屏多窗口模式保留顶部标题/状态栏安全区
        val split = CockpitSafeInsets.compute(
            cutoutLeft = 0, cutoutTop = 0, cutoutRight = 0, cutoutBottom = 0,
            tappableLeft = 0, tappableTop = 72, tappableRight = 0, tappableBottom = 0,
            statusTop = 72, inMultiWindow = true,
        )
        assertEquals(SafePadding(0, 72, 0, 0), split)
    }

    @Test fun sheetOriginsMatchActualButtons() {
        for (g in listOf(CockpitGeometry(960, 460), CockpitGeometry(1952, 945), CockpitGeometry(1920, 1080), CockpitGeometry(2412, 1080))) {
            val cx = g.designW * .5f
            val cy = g.designH * .5f
            assertEquals(cx, g.x(g.screenX(cx)), .001f)
            assertEquals(cy, g.y(g.screenY(cy)), .001f)
            val setCap = g.layout.topCapsules.last()
            assertEquals("settings", g.hit(setCap.x + setCap.w * .5f, g.layout.barY, false, false))
        }
    }

    @Test fun barsOutsideExtremeRatiosCannotActuateControls() {
        val ultraWide = CockpitGeometry(3000, 1000) // ar=3.0 > 2.38, has side bars
        assertTrue(ultraWide.left > 0f)
        assertNull(ultraWide.hit(ultraWide.x(2f), ultraWide.y(500f), false, false))
        val tall = CockpitGeometry(1000, 1000) // ar=1.0 < 1.56, has top/bottom bars
        assertTrue(tall.top > 0f)
        assertNull(tall.hit(tall.x(500f), tall.y(2f), false, false))
    }

    @Test fun fiveTopButtonsAndNoExtraHitTargetAcrossRatios() {
        for ((w, h) in listOf(1952 to 945, 1920 to 1080, 2412 to 1080, 960 to 460)) {
            val g = CockpitGeometry(w, h)
            val l = g.layout
            val ids = (0..l.designW.toInt()).mapNotNull { g.hit(it.toFloat(), l.barY, false, false) }.distinct()
            assertEquals("ratio $w x $h", listOf("aircraft", "yoke", "takeover", "calibrate", "settings"), ids)
            val gapMid = (l.topCapsules[0].x + l.topCapsules[0].w + l.topCapsules[1].x) * .5f
            assertNull(g.hit(gapMid, l.barY, false, false))
            assertNull(g.hit(l.topCapsules[4].x + 20f, l.cardTop + 2f, false, false))
        }
    }

    @Test fun throttleAndFlapsAndSpoilersUseFullTravel() {
        for ((w, h) in listOf(1952 to 945, 1920 to 1080, 2412 to 1080)) {
            val g = CockpitGeometry(w, h)
            val l = g.layout
            assertEquals(1f, axis("throttle", l.thRailX, l.thStartY, false, g), .001f)
            assertEquals(0f, axis("throttle", l.thRailX, l.thEndY, false, g), .001f)
            assertEquals(1f, axis("spoilers", l.spRailX, l.spStartY, false, g), .001f)
            assertEquals(0f, axis("spoilers", l.spRailX, l.spEndY, false, g), .001f)
            for (i in 0..4) {
                val y = l.flStartY + (l.flEndY - l.flStartY) * (i * .25f)
                assertEquals(1f - i * .25f, axis("flaps", l.flRailX, y, false, g), .001f)
            }
        }
    }

    @Test fun rudderHasSameMidpointInBothModes() {
        for ((w, h) in listOf(1952 to 945, 1920 to 1080, 2412 to 1080)) {
            val g = CockpitGeometry(w, h)
            val l = g.layout
            for (f18 in listOf(false, true)) {
                val start = if (f18) l.rudStartF18 else l.rudStartNormal
                val end = if (f18) l.rudEndF18 else l.rudEndNormal
                assertEquals(.5f, axis("rudder", (start + end) * .5f, l.rudRailY, f18, g), .001f)
                assertEquals(0f, axis("rudder", start, l.rudRailY, f18, g), .001f)
                assertEquals(1f, axis("rudder", end, l.rudRailY, f18, g), .001f)
            }
        }
    }

    @Test fun separateGroundKeysAndOptionalTrim() {
        val g = CockpitGeometry(1952, 945)
        val l = g.layout
        assertEquals("nws", hit(l.nwsCx, l.sideBtnCy, f18 = true, g = g))
        assertEquals("gear", hit(l.gearCx, l.sideBtnCy, f18 = true, g = g))
        assertEquals("rudder", hit(l.gearCx, l.sideBtnCy, f18 = false, g = g))
        assertNull(hit(l.trimMinCx, l.trimCy, f18 = true, trim = false, g = g))
        assertNull(hit(l.trimMinCx, l.trimCy, f18 = false, trim = true, g = g))
        assertEquals("trimMinus", hit(l.trimMinCx, l.trimCy, f18 = true, trim = true, g = g))
        assertEquals("trimPlus", hit(l.trimPluCx, l.trimCy, f18 = true, trim = true, g = g))
    }

    @Test fun actionButtonsHaveCleanGapsAndNoAttitudeInput() {
        for ((w, h) in listOf(1952 to 945, 1920 to 1080, 2412 to 1080)) {
            val g = CockpitGeometry(w, h)
            val l = g.layout
            assertEquals("apDisc", hit(l.actCx, l.apCy, g = g))
            assertEquals("brake", hit(l.actCx, l.brakeCy, g = g))
            assertEquals("parking", hit(l.actCx, l.parkCy, g = g))
            assertEquals("spoilerArm", hit(l.spArmCx, l.spArmCy, g = g))
            assertNull(hit(l.actCx, (l.apCy + l.apHh + l.brakeCy - l.brakeHh) * .5f, g = g))
            assertNull(hit(l.actCx, (l.brakeCy + l.brakeHh + l.parkCy - l.parkHh) * .5f, g = g))
            assertNull(hit(l.attCx, l.attCy, g = g))
        }
    }
}
