package com.airyoke.core

import com.airyoke.link.AuxControls
import com.airyoke.link.Protocol
import com.airyoke.link.SendPolicy
import org.junit.Assert.*
import org.junit.Test

class TouchSteeringTest {
    @Test fun touchWithoutImuMatchesBridgeWireVector() {
        val touch = TouchSteering.read(1f, held = true, ready = true, profile = null)
        val state = Protocol.State(42, Protocol.aircraftFlags(AircraftType.GENERIC.wireId),
            0, 0, Protocol.axisToWire(touch.rudder), 0, AuxControls(touchRudder = touch.active).buttons,
            0, 1000, 91, 65535, 20, steering = Protocol.axisToWire(touch.wheel))
        assertFalse(state.calibrated)
        val bytes = ByteArray(Protocol.STATE_SIZE)
        Protocol.encodeState(state, bytes)
        assertEquals("C0A108182A00000000000000FF7F000080000000E80300005B000000FFFF1400000000000000000000000000791C",
            bytes.joinToString("") { "%02X".format(it.toInt() and 255) })
        assertEquals(state, Protocol.decodeState(bytes, bytes.size))
        val policy = SendPolicy()
        policy.sent(state, 1000)
        assertTrue(policy.due(state.copy(buttons = 0), 1001))
    }

    @Test fun neutralIsNeverArmed() {
        for (profile in listOf(null, GroundProfile())) {
            assertFalse(TouchSteering.read(.95f, false, true, profile).active)
            assertFalse(TouchSteering.read(.95f, true, false, profile).active)
            assertFalse(TouchSteering.read(0f, true, true, profile).active)
            assertFalse(TouchSteering.read(Float.NaN, true, true, profile).active)
        }
        assertFalse(TouchSteering.read(.01f, true, true, GroundProfile()).active)
    }

    @Test fun wheelAndRudderKeepIndependentGainsAndRoute() {
        val p = GroundProfile(50, 100, 0, 0)
        assertEquals(TouchSteering(-.25f, -.5f), TouchSteering.read(-.5f, true, true, p))
        assertEquals(TouchSteering(.25f, .5f), TouchSteering.read(.5f, true, true, p))
        assertEquals(TouchSteering(.25f, 0f), TouchSteering.read(.5f, true, true, p.copy(route = 3)))
        assertEquals(TouchSteering(-1f, 0f), TouchSteering.read(-2f, true, true, null))
    }
}
