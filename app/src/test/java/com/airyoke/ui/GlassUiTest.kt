package com.airyoke.ui

import com.airyoke.ui.glass.Drop
import com.airyoke.ui.glass.LiquidGlassShader
import com.airyoke.ui.glass.SheetMorphGeometry
import com.airyoke.ui.motion.JellyShape
import com.airyoke.ui.motion.LiquidSliderPhysics
import com.airyoke.ui.motion.Spring
import com.airyoke.ui.theme.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class GlassUiTest {
    @Test fun defaultsMatchPrototype() {
        val theme = FlClashTheme()
        val p = theme.colors()
        assertTrue(theme.glass)
        assertEquals(82,theme.clarity)
        assertEquals(Brightness.LIGHT,theme.brightness)
        assertEquals(ColorStyle.VIVID,theme.style)
        assertEquals(Seed.BLUE,theme.seed)
        assertEquals(opaque(0x007aff),p.primary)
        assertEquals(opaque(0xf1f2f6),p.page)
        assertEquals(-1,p.card)
        assertEquals(opaque(0xeff1f6),p.block)
        assertEquals(opaque(0xe4e7f0),p.inset)
    }
    @Test fun seedAndStyleKeepAlertsIndependent() {
        for (mode in Brightness.entries) {
            val control = FlClashTheme(mode).colors()
            for (style in ColorStyle.entries) for (seed in Seed.entries) {
                val p = FlClashTheme(mode,style,seed).colors()
                assertEquals(control.green,p.green)
                assertEquals(control.amber,p.amber)
                assertEquals(control.red,p.red)
                assertEquals(4,setOf(p.page,p.card,p.block,p.inset).size)
                assertNotEquals(p.ink,p.card)
                if (style == ColorStyle.MONO)
                    assertEquals(opaque(if (mode == Brightness.LIGHT) 0x18191d else 0xf2f2f7),p.primary)
            }
        }
    }
    @Test fun blackAndSoftColors() {
        val p = FlClashTheme(Brightness.BLACK,ColorStyle.SOFT,Seed.TEAL).colors()
        assertEquals(opaque(0),p.page)
        assertEquals(opaque(0x161619),p.card)
        assertEquals(opaque(0x72bdb3),p.primary)
    }
    @Test fun fadeStartsAndEndsExactly() {
        val p = FlClashTheme().colors()
        val q = FlClashTheme(Brightness.BLACK,ColorStyle.TINTED,Seed.AMBER).colors()
        assertEquals(p,p.blend(q,0f))
        assertEquals(q,p.blend(q,1f))
        assertEquals(.5f,p.blend(q,.5f).darkness,.0001f)
    }
    @Test fun allClarityValuesAreContinuous() {
        var old = Optics(0,0f)
        for (i in 1..100) {
            val next = Optics(i,0f)
            assertTrue(old.neutral-next.neutral in 0f..0.025f)
            assertTrue(old.active-next.active in 0f..0.018f)
            assertTrue(old.frost>=next.frost)
            assertTrue(old.haze>=next.haze)
            old = next
        }
        assertEquals(0f,old.neutral,0f)
        assertEquals(.12f,old.active,.001f)
        assertEquals(0f,old.frost,0f)
        assertEquals(0f,old.haze,0f)
    }
    @Test fun sheetIsIndependentOfTransparency() {
        for (dark in listOf(0f,.5f,1f)) {
            val reference = Optics(82,dark)
            for (i in -1..101) {
                val o = Optics(i,dark)
                assertEquals(reference.panelAlpha,o.panelAlpha,0f)
                assertEquals(reference.panelFrost,o.panelFrost,0f)
                assertEquals(.22f,o.panelHaze,0f)
            }
        }
    }
    @Test fun flatButtonAndCrystalUseDifferentInk() {
        val p = FlClashTheme().colors()
        val o = Optics(100,0f)
        assertEquals(p.onPrimary,o.activeInk(p,p.primary,false))
        assertNotEquals(p.onPrimary,o.activeInk(p,p.primary,true))
    }
    @Test fun closeNeverReopensAfterFrameHitch() {
        for (fps in listOf(30,60,90,120,144)) {
            val s = Spring(1f)
            s.target = 0f
            var previous = s.x
            repeat(2*fps) {
                val x = s.step(if (it==3) .38f else 1f/fps,310f,.94f,true)
                assertTrue(x in 0f..previous)
                previous = x
            }
            assertFalse(s.moving)
            assertEquals(0f,s.x,0f)
        }
    }
    @Test fun rudderOvershootsVisuallyAndSleeps() {
        val s = Spring(1f)
        s.target = 0f
        var peak = 0f
        repeat(300) { peak = minOf(peak,s.step(1f/120f,205f,.48f)) }
        assertTrue(peak in -.24f..-.12f)
        assertFalse(s.moving)
    }
    @Test fun tabAndLensStayFiniteAfterLongPause() {
        for ((k,damping) in listOf(600f to .9f,920f to .9f,295f to .56f,240.25f to .8f)) {
            val s = Spring()
            s.target = 1f
            repeat(50) { assertTrue(abs(s.step(1.7f,k,damping))<1.5f) }
            assertFalse(s.moving)
        }
    }
    @Test fun denseScalePreservesBothEndsWithoutOverlaps() {
        for (count in 2..64) for (height in listOf(72f,128f,236f,296f)) {
            val step = scaleStep(count,height,17f)
            val shown = (0 until count).filter { visibleScale(it,count-1,step) }
            assertEquals(0,shown.first())
            assertEquals(count-1,shown.last())
            for ((a,b) in shown.zipWithNext()) assertTrue((b-a)*height/(count-1)>=16.99f)
        }
    }
    @Test fun jellyShapeStretchesCompressesAndReboundsAcrossRefreshRates() {
        for (fps in listOf(30, 60, 90, 120, 144)) {
            val dt = 1f / fps
            val shape = JellyShape()
            var peakStretch = 1f
            var minSquash = 1f
            // 加速滑动：沿运动方向伸长
            repeat((fps * 0.16f).toInt().coerceAtLeast(4)) {
                val s = shape.step(dt, 680f)
                peakStretch = maxOf(peakStretch, s)
            }
            assertTrue("fps=$fps peak=$peakStretch", peakStretch > 1.20f)
            // 反向瞬间产生明显压扁回落，急停时压缩至静止轮廓以下（< 0.96）
            var dipAfterReverse = peakStretch
            repeat((fps * 0.06f).toInt().coerceAtLeast(2)) {
                dipAfterReverse = minOf(dipAfterReverse, shape.step(dt, -360f))
            }
            assertTrue("fps=$fps peak=$peakStretch dip=$dipAfterReverse", dipAfterReverse < peakStretch - 0.08f)
            // 随后反向急停并回弹静止到 1.0
            var finalScale = 1f
            repeat(fps * 2) {
                finalScale = shape.step(dt, 0f)
                minSquash = minOf(minSquash, finalScale)
            }
            assertTrue("fps=$fps squash=$minSquash", minSquash < 0.96f)
            assertEquals(1f, finalScale, 0.002f)
            assertFalse(shape.moving)
        }
    }
    @Test fun dispatchPolicyFlushesTouchesImmediatelyAndThrottlesIdle() {
        val policy = SurfaceDispatchPolicy(idleHeartbeatMs = 1000L, overlayPollMs = 16L)
        // 首帧必发
        assertTrue(policy.shouldSend(0L, firstFrame = true, overlayOpen = false, hasQueuedEvents = false, stateChanged = false))
        policy.markSent(0L)
        // 完全空闲态 1 秒内抑制 50Hz 重复 IPC，满 1 秒发 1 次保活
        var sentInIdleSecond = 0
        for (t in 20L..980L step 20L) {
            if (policy.shouldSend(t, firstFrame = false, overlayOpen = false, hasQueuedEvents = false, stateChanged = false)) {
                sentInIdleSecond++
            }
        }
        assertEquals(0, sentInIdleSecond)
        assertTrue(policy.shouldSend(1000L, firstFrame = false, overlayOpen = false, hasQueuedEvents = false, stateChanged = false))
        policy.markSent(1000L)
        // 触摸到达时：空闲直接 0ms 冲刷；在途不并发而是登记回调瞬间排空
        assertTrue(policy.requestImmediateFlush(inFlight = false))
        assertTrue(policy.shouldSend(1005L, firstFrame = false, overlayOpen = false, hasQueuedEvents = true, stateChanged = false))
        policy.markSent(1005L)
        assertFalse(policy.requestImmediateFlush(inFlight = true))
        assertTrue(policy.shouldDrainAfterReply(hasQueuedEvents = true))
        assertFalse(policy.shouldDrainAfterReply(hasQueuedEvents = false))
        // 弹层打开时保持 >=16ms 轮询以同步收起结束态
        assertTrue(policy.shouldSend(1025L, firstFrame = false, overlayOpen = true, hasQueuedEvents = false, stateChanged = false))
    }

    @Test fun advancedMenuHidesDuplicateThemeTabWhileFirstLevelKeepsIt() {
        assertFalse(ControlSettingsDialog.showsThemeTab(advancedOnly = true))
        assertTrue(ControlSettingsDialog.showsThemeTab(advancedOnly = false))
    }

    @Test fun unifiedLiquidSliderPhysicsMatchesHorizontalAndVerticalBehavior() {
        for (vertical in listOf(false, true)) {
            val ph = LiquidSliderPhysics(0.2f)
            val spanDp = 350f
            val rest = ph.deform(16f, 11.5f, vertical)
            assertEquals(16f, rest.hw, .01f)
            assertEquals(11.5f, rest.hh, .01f)

            // 按下并快速滑动：沿运动轴拉长，垂直轴守恒收缩
            ph.dragging = true
            var peakAlong = 0f
            repeat(12) { i ->
                ph.setFingerRaw(0.2f + (i + 1) * 0.06f)
                ph.step(1f / 60f, spanDp)
                val d = ph.deform(16f, 11.5f, vertical)
                val along = if (vertical) d.hh / 11.5f else d.hw / 16f
                peakAlong = maxOf(peakAlong, along)
            }
            assertTrue("vertical=$vertical peakAlong=$peakAlong", peakAlong > 1.50f)

            // 急停：立即出现低于 1.0 的压扁并弹性回弹
            var minStretch = 1f
            repeat(30) {
                ph.step(1f / 60f, spanDp)
                minStretch = minOf(minStretch, ph.stretch)
            }
            assertTrue("vertical=$vertical minStretch=$minStretch", minStretch < 0.96f)

            // 拖过端点产生一致的橡皮筋微过冲（0 < over <= 0.035），松手平滑回弹归位到 1.0
            ph.setFingerRaw(1.4f)
            repeat(15) { ph.step(1f / 60f, spanDp) }
            assertTrue("overshoot=${ph.pos}", ph.pos in 1.005f..1.036f)
            ph.dragging = false
            ph.target = 1f
            repeat(120) { ph.step(1f / 60f, spanDp) }
            assertEquals(1f, ph.pos, .002f)
            assertEquals(1f, ph.stretch, .003f)
            assertFalse(ph.moving)
        }
    }

    @Test fun secondaryMenuMorphsFromAndBackToTriggerButtonWithoutEmptyGhostCapsule() {
        val d = 3f
        // 模拟 2048x945（682x315 dp）下 ControlSettingsDialog 内「横握」与「预设」下拉菜单
        for ((ax, ay, aw, ah) in listOf(
            listOf(189f * d, 67f * d, 92f * d, 36f * d), // 横握按钮
            listOf(464f * d, 67f * d, 90f * d, 36f * d), // 预设按钮（位于灵敏度轨道上方）
        )) {
            val openStart = SheetMorphGeometry.evaluate(
                t = 0f, wiggle = 0f, closing = false, menu = true, density = d,
                ax = ax, ay = ay, aw = aw, ah = ah,
                safeLeft = 96f, safeTop = 0f, safeRight = 2048f, safeBottom = 945f,
                panelWidth = 218f * d, panelHeight = 138f * d,
            )
            // t=0 必须精确重合触发按钮（绝不能掉到下方灵敏度轨道！）
            assertEquals(ax, openStart.x, .5f)
            assertEquals(ay, openStart.y, .5f)
            assertEquals(aw, openStart.w, .5f)
            assertEquals(ah, openStart.h, .5f)
            assertEquals(0f, openStart.shellAlpha, .001f)

            // 逐帧模拟关闭：必须沿连续路径缩回触发按钮，且绝不出现 contentAlpha=0 但 shellAlpha 仍接近不透明的空胶囊
            val spring = Spring(1f)
            spring.target = 0f
            var prevDist = Float.MAX_VALUE
            var finished = false
            repeat(120) {
                val t = spring.step(1f / 60f, 340f, .94f, true)
                val fr = SheetMorphGeometry.evaluate(
                    t = t, wiggle = 0f, closing = true, menu = true, density = d,
                    ax = ax, ay = ay, aw = aw, ah = ah,
                    safeLeft = 96f, safeTop = 0f, safeRight = 2048f, safeBottom = 945f,
                    panelWidth = 218f * d, panelHeight = 138f * d,
                )
                val dist = kotlin.math.hypot((fr.x + fr.w * .5f) - (ax + aw * .5f), (fr.y + fr.h * .5f) - (ay + ah * .5f))
                assertTrue("closing must move toward trigger btn: dist=$dist prev=$prevDist", dist <= prevDist + 1f)
                prevDist = dist
                if (fr.contentAlpha == 0f) {
                    assertTrue("no opaque empty capsule: shellAlpha=${fr.shellAlpha}", fr.shellAlpha < .35f)
                }
                if (fr.finishedClose) finished = true
            }
            assertTrue("menu must cleanly finish close", finished)
            assertTrue("final frame returns to trigger button", prevDist < 2f)
        }
    }

    @Test fun glassRenderBoundsExpandToPreventCroppingPressedButtonsAndSliders() {
        val d = 3f
        // 1. 「吸附·中」按钮（77x42dp）按下膨胀 1.32x + 拉扯 5dp
        val snapDrop = Drop().apply {
            place(38.5f * d + 5f * d, 21f * d + 3f * d, 48.3f * d, 25.1f * d, 25.1f * d)
        }
        val bSnap = LiquidGlassShader.renderBounds((77 * d).toInt(), (42 * d).toInt(), 4f * d, arrayOf(snapDrop), 1)
        assertTrue(bSnap.ox <= snapDrop.x - snapDrop.hw - 4f * d)
        assertTrue(bSnap.oy <= snapDrop.y - snapDrop.hh - 4f * d)
        assertTrue(bSnap.ox + bSnap.rw >= snapDrop.x + snapDrop.hw + 4f * d)
        assertTrue(bSnap.oy + bSnap.rh >= snapDrop.y + snapDrop.hh + 4f * d)

        // 2. 「取消」按钮（67x42dp）按下膨胀同样不被裁切
        val cancelDrop = Drop().apply {
            place(33.5f * d, 21f * d, 41.6f * d, 25.1f * d, 25.1f * d)
        }
        val bCancel = LiquidGlassShader.renderBounds((67 * d).toInt(), (42 * d).toInt(), 4f * d, arrayOf(cancelDrop), 1)
        assertTrue(bCancel.ox <= cancelDrop.x - cancelDrop.hw - 4f * d)
        assertTrue(bCancel.ox + bCancel.rw >= cancelDrop.x + cancelDrop.hw + 4f * d)

        // 3. GlassRange 滑杆在左端过冲并极限拉伸时不被裁切
        val rangeDrop = Drop().apply {
            place(10f * d, 20f * d, 30.5f * d, 19.5f * d, 19.5f * d)
        }
        val bRange = LiquidGlassShader.renderBounds((388 * d).toInt(), (40 * d).toInt(), 4f * d, arrayOf(rangeDrop), 1)
        assertTrue(bRange.ox <= rangeDrop.x - rangeDrop.hw - 4f * d)
        assertTrue(bRange.oy <= rangeDrop.y - rangeDrop.hh - 4f * d)
        assertTrue(bRange.oy + bRange.rh >= rangeDrop.y + rangeDrop.hh + 4f * d)
    }

    @Test fun glassHealthToleratesPendingScriptAndRecoversWithoutFallback() {
        val h = CockpitGlassHealth(maxConsecutiveNulls = 3)
        // 脚本尚未挂载前返回 __pending__，不误触发降级或回退
        repeat(5) {
            assertEquals(CockpitGlassHealth.Outcome.Pending, h.onRawResult("\"__pending__\""))
        }
        // 偶发 1~2 次瞬态 null 不立即杀死座舱，恢复后计数清零
        assertEquals(CockpitGlassHealth.Outcome.TransientNull, h.onRawResult("null"))
        assertEquals(CockpitGlassHealth.Outcome.TransientNull, h.onRawResult(null))
        assertNull(h.onRawResult("{\"open\":false,\"glassMode\":\"webgl\"}"))
        assertEquals(CockpitGlassHealth.Outcome.WebGl, h.onGlassReport("webgl", ""))
        // 真正连续 3 次 null 才进入致命回退
        assertEquals(CockpitGlassHealth.Outcome.TransientNull, h.onRawResult("null"))
        assertEquals(CockpitGlassHealth.Outcome.TransientNull, h.onRawResult("null"))
        assertTrue(h.onRawResult("null") is CockpitGlassHealth.Outcome.FatalFallback)
    }

    @Test fun glassHealthRestoresWebGlSilentlyAfterContextLoss() {
        var notified = 0
        val h = CockpitGlassHealth(
            alreadyNotifiedDegraded = { notified > 0 },
            markNotifiedDegraded = { notified++ },
        )
        assertEquals(CockpitGlassHealth.Outcome.WebGl, h.onGlassReport("webgl", ""))
        // 上下文丢失进入 restoring：静默等待恢复，不弹提示
        repeat(20) {
            assertEquals(CockpitGlassHealth.Outcome.Restoring, h.onGlassReport("restoring", "context_lost"))
        }
        assertEquals(0, notified)
        // webglcontextrestored 后无缝回到真实 WebGL
        assertEquals(CockpitGlassHealth.Outcome.WebGl, h.onGlassReport("webgl", ""))
        assertEquals("webgl", h.currentMode())
        assertEquals(0, notified)
    }

    @Test fun glassHealthNotifiesAtMostOnceWhenTrulyDegradedAndNeverLoopsAcrossRestart() {
        var sessionNotified = false
        val firstRun = CockpitGlassHealth(
            alreadyNotifiedDegraded = { sessionNotified },
            markNotifiedDegraded = { sessionNotified = true },
        )
        val first = firstRun.onGlassReport("degraded", "no_webgl_context") as CockpitGlassHealth.Outcome.Degraded
        assertEquals("no_webgl_context", first.reason)
        assertTrue("first degraded report notifies once", first.shouldNotifyOnce)

        // 同会话后续数百帧不再重复弹提示
        repeat(100) {
            val next = firstRun.onGlassReport("degraded", "no_webgl_context") as CockpitGlassHealth.Outcome.Degraded
            assertFalse("must not spam toast on subsequent frames", next.shouldNotifyOnce)
        }

        // 同进程内 Activity 重建新的 CockpitSurface 也不循环弹提示
        val recreated = CockpitGlassHealth(
            alreadyNotifiedDegraded = { sessionNotified },
            markNotifiedDegraded = { sessionNotified = true },
        )
        val afterRestart = recreated.onGlassReport("degraded", "no_webgl_context") as CockpitGlassHealth.Outcome.Degraded
        assertFalse("must not loop toast after Activity restart", afterRestart.shouldNotifyOnce)
    }
}
