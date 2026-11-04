package com.airyoke.core

import com.airyoke.link.AuxControls
import org.junit.Assert.*
import org.junit.Test

class GenericControlsTest {
    @Test fun `接管无需回读且首次拖动前不能输出旧目标`() {
        val throttle = GenericThrottle()
        throttle.arm()
        assertTrue(throttle.armed)
        assertFalse(throttle.writing)
        throttle.move()
        assertTrue(throttle.writing)
    }

    @Test fun `交还和断线后不得自行恢复输出`() {
        val throttle = GenericThrottle()
        throttle.arm(); throttle.move(); throttle.release(); throttle.move()
        assertFalse(throttle.armed)
        assertFalse(throttle.writing)
        throttle.arm()
        assertFalse(throttle.writing)
    }

    @Test fun `通用机模编号独立且保留两个专用模式`() {
        assertEquals(AircraftType.GENERIC, AircraftType.fromId(3))
        assertEquals(AircraftType.INIBUILDS, AircraftType.fromId(1))
        assertEquals(AircraftType.FLYBYWIRE, AircraftType.fromId(2))
    }

    @Test fun `襟翼不同档位数均可精确往返且不污染减速板`() {
        for (count in listOf(2, 3, 4, 5, 9, 64)) {
            for (index in 0 until count) {
                assertEquals(index, GenericFlaps.index(GenericFlaps.fraction(index, count), count))
                val command = AuxControls(spoilers = 1f, flaps = index)
                assertEquals(index, command.aux ushr 10)
                assertEquals(1023, command.aux and 1023)
            }
        }
    }

    @Test fun `无襟翼和未知档位禁用操作`() {
        for (count in listOf(-1, 0, 1, 65, 255)) assertFalse(GenericFlaps.available(count))
    }
}
