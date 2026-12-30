package com.airyoke.ui

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CockpitWindowTest {
    private val none = SafePadding.ZERO
    private val leftCamera = SafePadding(96, 0, 0, 0)
    private val rightKeys = SafePadding(96, 0, 126, 0)

    @Test fun 多指拖动期间系统栏闪现又消失不改变整个挖孔安全区() {
        val gate = CockpitInsetsGate()
        assertEquals(leftCamera, gate.update(leftCamera, leftCamera, false))
        gate.beginTouch()
        repeat(100) {
            assertNull(gate.update(leftCamera, rightKeys, false))
            assertNull(gate.update(leftCamera, leftCamera, false))
        }
        assertNull(gate.endTouch())
        assertNull(gate.endTouch())
    }

    @Test fun 按住刹车时导航键换边只在最后抬手后采用最新边界() {
        val gate = CockpitInsetsGate()
        assertNull(gate.update(none, none, false))
        gate.beginTouch()
        assertNull(gate.update(none, SafePadding(0, 0, 90, 0), false))
        val bottom = SafePadding(0, 0, 0, 120)
        assertNull(gate.update(none, bottom, false))
        assertEquals(bottom, gate.endTouch())
        assertNull(gate.endTouch())
        assertEquals(none, gate.update(none, none, false))
    }

    @Test fun 挖孔换边和分屏立即应用且丢弃旧的系统栏变化() {
        val gate = CockpitInsetsGate()
        gate.update(leftCamera, leftCamera, false)
        gate.beginTouch()
        assertNull(gate.update(leftCamera, rightKeys, false))
        val rightCamera = SafePadding(0, 0, 96, 0)
        assertEquals(rightCamera, gate.update(rightCamera, rightCamera, false))
        val split = SafePadding(0, 75, 96, 0)
        assertEquals(split, gate.update(rightCamera, split, true))
        assertNull(gate.endTouch())
        assertEquals(leftCamera, gate.update(leftCamera, leftCamera, false))
    }

    @Test fun 手势保护限于启用的滑轨并跟随手柄且不挡系统强制区域() {
        val g = CockpitGeometry(1920, 920)
        val zones = CockpitGestureZones(SafePadding(64, 60, 64, 100), SafePadding(0, 60, 0, 64))
        val enabled = zones.forRails(g, 2f, none, 1f, 0f, true, false)
        assertEquals(3, enabled.size)
        val (th, fl, rud) = enabled
        assertEquals(64, th.right)
        assertEquals(1856, fl.left)
        assertTrue(th.top < g.screenY(g.layout.thStartY) && th.bottom > g.screenY(g.layout.thStartY))
        assertTrue(fl.top > th.top)
        assertEquals(400, fl.bottom - fl.top)
        assertEquals(400, th.bottom - th.top)
        assertEquals(856, fl.bottom)
        assertEquals(856, rud.bottom)
        assertEquals(820, rud.top)
        assertTrue(zones.forRails(g, 2f, none, null, null, false, true).isEmpty())
        val protected = zones.forRails(g, 2f, leftCamera, 0f, 1f, true, true)
        assertEquals(2, protected.size)
        assertTrue(protected.first().top < fl.top)
        assertTrue(protected.last().left > rud.left && protected.last().right < rud.right)
        assertTrue(zones.forRails(g, 2f, rightKeys, 0f, 1f, false, false).isEmpty())
        assertTrue(CockpitGestureZones(zones.system, zones.system)
            .forRails(g, 2f, none, 0f, 1f, true, false).isEmpty())
    }

    @Test fun 随机一万组尺寸挖孔密度和导航方式不侵占安全区() {
        val random = Random(35181)
        repeat(10_000) {
            val w = random.nextInt(600, 4097)
            val h = random.nextInt(420, 2201)
            val d = random.nextInt(4, 19) / 4f
            val cut = random.nextInt(0, 161)
            val pad = SafePadding(if (it % 2 == 0) cut else 0, random.nextInt(0, 81),
                if (it % 2 == 1) cut else 0, random.nextInt(0, 81))
            val g = CockpitGeometry(w - pad.left - pad.right, h - pad.top - pad.bottom)
            val system = SafePadding(random.nextInt(0, 121), 0, random.nextInt(0, 121), random.nextInt(0, 121))
            val mandatory = SafePadding(system.left / 4, 0, system.right / 4, random.nextInt(system.bottom + 1))
            val zones = CockpitGestureZones(system, mandatory)
                .forRails(g, d, pad, random.nextFloat(), random.nextFloat(), true, it % 2 == 0)
            for (zone in zones) {
                assertTrue(zone.left >= 0 && zone.right <= g.width && zone.right > zone.left)
                assertTrue(zone.top >= 0 && zone.bottom <= g.height && zone.bottom > zone.top)
                assertTrue(zone.left + pad.left >= mandatory.left)
                assertTrue(zone.right + pad.left <= w - mandatory.right)
                assertTrue(zone.bottom + pad.top <= h - mandatory.bottom)
                val side = zone.right + pad.left <= system.left || zone.left + pad.left >= w - system.right
                if (side) assertTrue(zone.bottom - zone.top <= d * 200)
                else assertTrue(zone.top + pad.top >= h - system.bottom)
            }
        }
    }
}
