package com.airyoke.core

import com.airyoke.link.Protocol
import org.junit.Assert.*
import org.junit.Test

class SimulatorPanelTest {
    private val t = Protocol.Telemetry(10, 0f, 0f, 0f, 0f, 0f, 0f,
        true, 0, false, 100, .1f, .3f, false, systemFlags = 1, aircraft = 4,
        steerLimit = 0f, ground = 2, gearNose = 1f, wheelAngle = -8f, loadG = 1f, trimPct = .2f)

    @Test fun panelRequiresFreshEcho() {
        val panel = SimulatorPanel()
        assertTrue(panel.request(2, t, 100))
        assertFalse(panel.request(3, t, 101))
        panel.update(t.copy(seq = 11, echoTimestampMs = 99, steerLimit = 22.5f), 110)
        assertEquals(2, panel.send(111))
        assertEquals(0, panel.send(300))
        panel.update(t.copy(seq = 12, echoTimestampMs = 110, steerLimit = 22.5f), 310)
        assertEquals(0, panel.command)
        assertFalse(panel.failed(311))
        assertTrue(panel.request(6, t, 400))
        panel.update(t, 1400)
        assertTrue(panel.failed(1401))
    }

    @Test fun groundAndModelGuards() {
        val panel = SimulatorPanel()
        assertFalse(panel.request(4, t, 10))
        assertFalse(panel.request(2, t.copy(aircraft = 3), 10))
        assertFalse(panel.request(2, t.copy(engineFlags = 16), 10))
        assertFalse(panel.request(2, t.copy(ground = 1), 10))
        assertFalse(panel.request(2, t.copy(steerLimit = Float.NaN), 10))
        assertTrue(panel.request(4, t.copy(ground = 1), 10))
        panel.update(null, 11)
        assertEquals(0, panel.send(12))
        assertEquals("动", SimulatorPanel.gear(.5f))
        assertEquals("—", SimulatorPanel.gear(Float.NaN))
    }

    @Test fun steeringIsIndependent() {
        val profile = GroundProfile(50, 200, 10, 0)
        assertEquals(0f, profile.map(.09f, true), .001f)
        assertEquals(-.5f, profile.map(-1f, false), .001f)
        assertEquals(1f, profile.map(.7f, true), .001f)
        assertEquals(0f, profile.map(Float.NaN, true), 0f)
    }

    @Test fun panelWireFormat() {
        val source = Protocol.State(1, 129, 0, 0, 16000, 0, 0, 0, 2000, 91,
            steering = 32767, command = 2, commandId = 1)
        val bytes = ByteArray(46)
        assertEquals(46, Protocol.encodeState(source, bytes))
        assertEquals(source, Protocol.decodeState(bytes, bytes.size))
        val telemetry = ByteArray(122)
        Protocol.encodeTelemetry(t, telemetry)
        assertEquals(t, Protocol.decodeTelemetry(telemetry, telemetry.size))
        assertEquals(-8f, java.nio.ByteBuffer.wrap(telemetry).order(java.nio.ByteOrder.LITTLE_ENDIAN).getFloat(82), 0f)
        assertEquals(2, telemetry[118].toInt())
        telemetry[118] = 0
        assertNull(Protocol.decodeTelemetry(telemetry, telemetry.size))
    }
}
