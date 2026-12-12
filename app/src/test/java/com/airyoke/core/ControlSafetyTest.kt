package com.airyoke.core

import com.airyoke.link.Protocol
import com.airyoke.core.ThrottleMonitor.State
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class ControlSafetyTest {
    private fun packet(seq: Int, flags: Int = 0x10) = Protocol.Telemetry(
        seq, 0f, 0f, 0f, 0f, 0f, 0f, false, 0, false, 100, 0f, 0f, false,
        systemFlags = flags or 1, aircraft = 3, ackSession = 321, echoTimestampMs = 1000)

    @Test fun sameOrEarlierFrameCannotCompleteRequest() {
        val req = AuxiliaryRequest<Boolean>("驻车")
        req.request(false, 100, 50)
        req.update(101, 50, false, 101)
        req.update(120, 49, false, 120)
        assertEquals(false, req.outgoing(128))
        req.update(150, 51, false, 150)
        assertFalse(req.waiting)
        assertFalse(req.failed(200))
        assertNull(req.outgoing(151))
    }

    @Test fun oldEchoCannotConfirmNewCommandEvenWithNewSequence() {
        val req = AuxiliaryRequest<Boolean>("驻车")
        val start = Int.MAX_VALUE.toLong() - 5
        req.request(true, start, 10)
        req.update(start + 5, 11, true, (start - 1).toInt())
        assertTrue(req.waiting)
        req.update(start + 20, 12, true, (start + 10).toInt())
        assertFalse(req.waiting)
        val monitor = ThrottleMonitor()
        monitor.update(1000, true, packet(9))
        assertEquals(State.PENDING, monitor.update(1010, true, packet(10, 0x30).copy(echoTimestampMs = 999)))
        assertEquals(State.WRITING, monitor.update(1030, true, packet(11, 0x30)))
    }

    @Test fun timeoutRollsBackThenAllowsRetry() {
        val req = AuxiliaryRequest<Int>("襟翼")
        req.request(3, 1000, 1)
        req.update(1799, 20, 2, 1799)
        assertEquals(3, req.outgoing(1799))
        assertNull(req.outgoing(1800))
        req.update(1800, 21, 2, 1800)
        assertTrue(req.failed(1800))
        assertFalse(req.waiting)
        assertFalse(req.failed(4800))
        req.request(3, 4810, 22)
        req.update(4850, 23, 3, 4850)
        assertFalse(req.waiting)
        assertFalse(req.failed(4850))
    }

    @Test fun disconnectAndNewSessionCannotReplay() {
        val req = AuxiliaryRequest<Boolean>("预位")
        req.request(true, 1, 200)
        req.update(10, null, null, 10)
        req.update(20, 201, true, 20)
        assertNull(req.outgoing(21))
        assertTrue(req.failed(21))
        req.cancel()
        assertFalse(req.failed(21))
    }

    @Test fun dragReplacesOldTargetAndSupportsWraparound() {
        val request = AuxiliaryRequest<Float>("减速板") { goal, actual -> abs(goal - actual) < .035f }
        request.request(.3f, 100, Int.MAX_VALUE - 1)
        request.request(.8f, 150, Int.MAX_VALUE)
        request.update(160, Int.MIN_VALUE, .3f, 160)
        assertTrue(request.waiting)
        request.update(180, Int.MIN_VALUE + 1, .78f, 180)
        assertFalse(request.waiting)
    }

    @Test fun tapJitterAndCancelNeverActivateThrottle() {
        val gesture = ThrottleDrag(12f)
        val manual = GenericThrottle()
        manual.arm()
        gesture.begin(240f)
        for (pos in listOf(240f, 245f, 228f)) if (gesture.move(pos)) manual.move()
        assertFalse(manual.writing)
        gesture.reset()
        assertFalse(gesture.move(310f))
        gesture.begin(5f)
        if (gesture.move(18f)) manual.move()
        assertTrue(manual.writing)
        assertTrue(gesture.move(6f))
        gesture.reset()
        gesture.begin(5f)
        assertFalse(gesture.move(5f))
    }

    @Test fun interruptionResetsOnlyOnce() {
        val continuity = ControlContinuity()
        assertTrue(continuity.interrupted(1000, 1))
        assertFalse(continuity.interrupted(1200, 1))
        assertTrue(continuity.interrupted(1401, 1))
        assertFalse(continuity.interrupted(1421, 1))
        assertTrue(continuity.interrupted(1441, 2))
        assertFalse(continuity.interrupted(1461, 2))
    }

    @Test fun cannotClaimOldOrUnconfirmedOutput() {
        val monitor = ThrottleMonitor()
        assertEquals(State.PENDING, monitor.update(1000, true, packet(1, 0x30)))
        assertEquals(State.PENDING, monitor.update(1100, true, packet(1, 0x30)))
        assertEquals(State.PENDING, monitor.update(1499, true, packet(2)))
        assertEquals(State.STOPPED, monitor.update(1500, true, packet(3)))
        assertEquals(State.IDLE, monitor.update(1501, false, packet(4)))
        assertEquals(State.UNVERIFIED, monitor.update(1502, true, packet(5, 0)))
    }

    @Test fun writtenRequiresNewFeedbackAndStopsOnLostOutput() {
        val monitor = ThrottleMonitor()
        monitor.update(1000, true, packet(8))
        assertEquals(State.WRITING, monitor.update(1050, true, packet(9, 0x30)))
        assertEquals(State.WRITING, monitor.update(1150, true, packet(9, 0x30)))
        assertEquals(State.STOPPED, monitor.update(1200, true, packet(10)))
        monitor.reset()
        assertEquals(State.STOPPED, monitor.update(1201, true, packet(11, 0x50)))
        assertEquals(State.STOPPED, monitor.update(1202, true, null))
    }

    @Test fun protocolSevenMaintains80BytesIncludingStatusBits() {
        for (flags in listOf(0x10, 0x30, 0x50)) {
            val source = packet(12, flags)
            val bytes = ByteArray(Protocol.TELEMETRY_SIZE)
            Protocol.encodeTelemetry(source, bytes)
            assertEquals(80, bytes.size)
            assertEquals(7, bytes[2].toInt())
            assertEquals(flags or 1, bytes[3].toInt())
            assertEquals(source, Protocol.decodeTelemetry(bytes, bytes.size))
        }
    }
}
