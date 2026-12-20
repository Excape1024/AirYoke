package com.airyoke.ui

import com.airyoke.ui.glass.ChoiceGesture
import com.airyoke.ui.glass.placeMenu
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class MenuInteractionTest {
    private val selection = ChoiceGesture(4)
    private fun begin(y: Float = 27f) = selection.start(2,70f,y,276f,216f)
    private fun slide(y: Float, pointer: Int = 2) = selection.move(pointer,70f,y,276f,216f)
    private fun up(y: Float, x: Float = 70f, pointer: Int = 2) =
        selection.finish(pointer,x,y,276f,216f)

    @Test fun tapSelectsEachAircraftExactlyOnce() {
        for (i in 0..3) {
            val y = 27f+54*i
            begin(y)
            assertEquals(i,up(y))
            assertEquals(-1,up(y))
        }
    }
    @Test fun continuousLensMotionInBothDirections() {
        begin()
        var last = 0f
        for (i in (0..215)+(215 downTo 0)) {
            slide(i.toFloat())
            assertEquals(i/54,selection.candidate)
            assertTrue(abs(selection.position-last)<.04f)
            last = selection.position
        }
        assertEquals(0,up(0f))
    }
    @Test fun lastEventDeterminesResult() {
        begin()
        slide(69f)
        assertEquals(3,up(210f))
        begin(206f)
        assertEquals(1,up(54f))
    }
    @Test fun noCommitOutsideOrCancelled() {
        for ((x,y) in listOf(-1f to 60f,276f to 40f,20f to 216f,20f to -1f,Float.NaN to 1f)) {
            begin()
            assertEquals(-1,up(y,x))
        }
        begin(); slide(140f); selection.cancel()
        assertEquals(-1,up(140f))
        assertEquals(-1,selection.candidate)
    }
    @Test fun secondaryPointerCannotCommitOrMove() {
        begin()
        slide(180f,8)
        assertEquals(0,selection.candidate)
        assertEquals(-1,up(200f,pointer=8))
        selection.cancel()
        assertEquals(-1,up(60f))
    }
    @Test fun anchoredAtTappedButtonInLandscape() {
        for ((width,height) in listOf(1280f to 591f,960f to 460f,640f to 320f)) {
            val d = if (width==1280f) 1.55f else 1f
            val left = width*.174f
            val anchorBottom = height*.35f
            val m = placeMenu(6*d,5*d,width-6*d,height-5*d,left,anchorBottom-38*d,
                anchorBottom,284*d,224*d,6*d)
            assertFalse(m.above)
            assertEquals(left,m.left,.01f)
            assertEquals(anchorBottom+6*d,m.edge,.01f)
            assertTrue(m.edge+224*d*m.scale<=height-5*d+.01f)
        }
    }
    @Test fun flipsAndClampsOnRightEdge() {
        val m = placeMenu(28f,4f,932f,452f,843f,351f,389f,218f,187f,6f)
        assertTrue(m.above)
        assertEquals(714f,m.left,0f)
        assertEquals(158f,m.y(187f),0f)
        for (i in 1..110) {
            val w = 218f*i/100
            val h = 187f*i/100
            assertTrue(m.x(w)+w<=932.01f)
            assertEquals(345f,m.y(h)+h,.001f)
        }
    }
    @Test fun shortWindowKeepsUsableArea() {
        val m = placeMenu(10f,6f,620f,254f,135f,104f,142f,284f,224f,6f)
        assertTrue(m.scale in .45f..1f)
        assertEquals(254f,m.y(224*m.scale)+224*m.scale,.01f)
    }
}
