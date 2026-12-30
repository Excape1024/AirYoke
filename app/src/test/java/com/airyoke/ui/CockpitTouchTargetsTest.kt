package com.airyoke.ui

import kotlin.math.hypot
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CockpitTouchTargetsTest {
    @Test fun 同分辨率改变密度只补足触控范围() {
        val g = CockpitGeometry(960, 460)
        val l = g.layout
        val normal = CockpitTouchTargets(g, 1f)
        val large = CockpitTouchTargets(g, 1.125f)
        // 1.125 倍密度下 48dp 对应画布的 54 个单位。检验上下边缘及显示范围之外的抬手。
        for (offset in listOf(-26.99f, 26.99f)) {
            val y = l.trimCy + offset
            assertNull(normal.hit(l.trimPluCx, y, true, true))
            assertNull(large.hit(l.trimPluCx, y, true, false))
            assertNull(large.hit(l.trimPluCx, y, false, true))
            assertEquals("trimPlus", large.hit(l.trimPluCx, y, true, true))
            assertEquals("trimMinus", large.hit(l.trimMinCx, y, true, true))
            assertEquals("nws", large.hit(l.nwsCx, l.sideBtnCy + offset, true, false))
            assertEquals("gear", large.hit(l.gearCx, l.sideBtnCy + offset, true, false))
            assertEquals("rudder", large.hit(l.gearCx, l.sideBtnCy + offset, false, false))
        }
        for (cap in l.topCapsules) {
            val x = cap.x + cap.w * .5f
            // 顶栏与下方卡片保留间隙，触控区可向上偏移以保持 48dp。
            val bottom = l.cardTop - .5f
            assertEquals(cap.id, normal.hit(x, bottom - .01f, false, false))
            assertEquals(cap.id, normal.hit(x, bottom - 47.99f, false, false))
            assertNull(large.hit(x, l.cardTop + 2f, true, true))
        }
    }

    @Test fun 小屏幕仍保留危险操作之间的空隙及仪表区域() {
        for (w in 1000..3000 step 5) {
            val g = CockpitGeometry(w, 1000)
            val map = CockpitTouchTargets(g, 5f)
            val l = g.layout
            fun blank(x: Float, y: Float) = assertNull(map.hit(x, y, true, true))
            for ((a, b) in l.topCapsules.zipWithNext()) blank((a.x + a.w + b.x) / 2f, l.barY)
            blank(l.actCx, (l.apCy + l.apHh + l.brakeCy - l.brakeHh) / 2f)
            blank(l.actCx, (l.brakeCy + l.brakeHh + l.parkCy - l.parkHh) / 2f)
            blank(l.spArmCx, (l.spDividerY + l.rudderY) / 2f)
            blank(l.gearCx - l.sideBtnHw - 3.5f, l.sideBtnCy)
            blank(l.nwsCx + l.sideBtnHw + 3.5f, l.sideBtnCy)
            blank(l.xCtr - l.gap / 2f, l.sideBtnCy)
            blank(l.xAct - l.gap / 2f, l.parkCy)
            blank(l.xFl - l.gap / 2f, l.parkCy)
            blank(l.attCx, l.attCy)
            val single = CockpitGeometry.computeLayout(g.designW, g.designH, hasSecondLine = false)
            // 单行读数的姿态仪最大，配平扩展区的内侧底角也必须位于外圈之外。
            for (x in listOf(l.trimMinCx + l.trimHw + 8f, l.trimPluCx - l.trimHw - 8f)) {
                assertTrue(hypot(x - single.attCx, l.trimCy + 30f - single.attCy) > single.attR + 5f)
            }
        }
    }

    @Test fun 禁止黑边和无效位置触发操纵() {
        val wide = CockpitGeometry(3000, 1000)
        val tall = CockpitGeometry(1000, 1000)
        val w = CockpitTouchTargets(wide, 4f)
        val t = CockpitTouchTargets(tall, 4f)
        val l = wide.layout
        for (x in listOf(wide.x(0f), wide.x(2999f), Float.NaN, Float.NEGATIVE_INFINITY)) {
            assertNull(w.hit(x, l.thStartY, true, true))
        }
        for (y in listOf(tall.y(0f), tall.y(999f), Float.NaN, Float.POSITIVE_INFINITY)) {
            assertNull(t.hit(tall.layout.actCx, y, true, true))
        }
        assertNull(CockpitTouchTargets(CockpitGeometry(0, 0), 3f).hit(50f, 100f, false, false))
    }

    @Test fun 跨屏幕尺寸保留原有操作和滑轨全行程() {
        val random = Random(706)
        repeat(10_000) {
            val g = CockpitGeometry(random.nextInt(560, 4001), random.nextInt(420, 1901))
            val l = g.layout
            val map = CockpitTouchTargets(g, random.nextInt(4, 19) * .25f)
            val f18 = random.nextBoolean()
            val trim = random.nextBoolean()
            for (v in listOf(0f, .5f, 1f)) {
                fun axis(name: String, x: Float, y: Float) {
                    val px = g.x(g.screenX(x))
                    val py = g.y(g.screenY(y))
                    assertEquals(name, map.hit(px, py, f18, trim))
                    assertEquals(v, g.fraction(name, px, py, f18), .0001f)
                }
                axis("throttle", l.thRailX, l.thEndY - (l.thEndY - l.thStartY) * v)
                axis("spoilers", l.spRailX, l.spEndY - (l.spEndY - l.spStartY) * v)
                axis("flaps", l.flRailX, l.flEndY - (l.flEndY - l.flStartY) * v)
                val start = if (f18) l.rudStartF18 else l.rudStartNormal
                val end = if (f18) l.rudEndF18 else l.rudEndNormal
                axis("rudder", start + (end - start) * v, l.rudRailY)
            }
            repeat(12) {
                val x = random.nextFloat() * g.designW
                val y = random.nextFloat() * g.designH
                val old = g.hit(x, y, f18, trim)
                if (old != null) assertEquals(old, map.hit(x, y, f18, trim))
            }
        }
    }
}
