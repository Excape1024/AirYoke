package com.airyoke.ui

import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AttitudeFitTest {
    @Test fun 仪表在一行或两行读数之间切换不移动任何操纵区域() {
        for (width in 1000..3000 step 5) {
            val (w, h) = CockpitGeometry.designSizeFor(width, 1000)
            val full = CockpitGeometry.computeLayout(w, h)
            val single = CockpitGeometry.computeLayout(w, h, hasSecondLine = false)
            assertEquals(full, single.copy(attCy = full.attCy, attR = full.attR))
            assertTrue(single.attR > full.attR)
            // 连同上版宽高比限制比较，满数据时的仪表也不能变小。
            assertTrue(full.attR >= minOf((full.centerH - 85f) * .485f, (full.wCtr - 28f) * .44f))
        }
    }

    @Test fun 最大正圆及外圈不得盖住飞行数据配平按钮和状态条() {
        for (width in 1000..3000 step 5) {
            val (w, h) = CockpitGeometry.designSizeFor(width, 1000)
            for (twoLines in listOf(false, true)) {
                val l = CockpitGeometry.computeLayout(w, h, twoLines)
                val upper = l.cardTop + if (twoLines) 48f else 32f
                val lower = l.cardTop + l.centerH - 29f
                val outer = l.attR + 5f
                assertTrue(l.attCy - outer >= upper - .001f)
                assertTrue(l.attCy + outer <= lower + .001f)
                assertTrue(l.attCx - outer >= l.xCtr)
                assertTrue(l.attCx + outer <= l.xCtr + l.wCtr)
                // 两侧配平按钮靠近仪表的下角必须在外圈之外。
                for (x in listOf(l.trimMinCx + l.trimHw, l.trimPluCx - l.trimHw)) {
                    assertTrue(hypot(l.attCx - x, l.attCy - l.trimCy - l.trimHh) > outer)
                }
                assertEquals(minOf(lower - upper - 10f, l.wCtr - 12f), l.attR * 2f, .001f)
            }
        }
    }
}
