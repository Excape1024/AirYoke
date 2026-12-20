package com.airyoke.ui

import com.airyoke.link.Protocol
import org.junit.Assert.assertEquals
import org.junit.Test

class GearIndicationTest {
    // These are the three position values observed when 2.3.3 remained amber.
    private val sample = Protocol.Telemetry(1, 0f, 0f, 0f, 0f, 0f, 0f, false, 0, false,
        100, .1f, .3f, false, systemFlags = 1, aircraft = 4,
        gearNose = .93f, gearLeft = .92f, gearRight = .92f)

    @Test fun wireHandleWinsForBothPositionsWithIdenticalLegReadings() {
        val wire = ByteArray(Protocol.TELEMETRY_SIZE)
        for (down in listOf(false, true, false)) {
            Protocol.encodeTelemetry(sample.copy(gearDown = down), wire)
            assertEquals(if (down) 1 else 0, wire[32].toInt())
            val packet = requireNotNull(Protocol.decodeTelemetry(wire, wire.size))
            val little = java.nio.ByteBuffer.wrap(wire).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            assertEquals(.93f, little.getFloat(90), 0f)
            assertEquals(.92f, little.getFloat(94), 0f)
            assertEquals(.92f, little.getFloat(98), 0f)
            assertEquals(if (down) GearIndication.DOWN else GearIndication.UP, GearIndication.read(packet, 0))
        }
    }

    @Test fun noLegStateCanOverrideTheLever() {
        for (value in listOf(0f, .01f, .51f, .99f, 1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val t = sample.copy(gearNose = value, gearLeft = 1f - value, gearRight = Float.NaN)
            assertEquals(GearIndication.UP, GearIndication.read(t, 0))
            assertEquals(GearIndication.DOWN, GearIndication.read(t.copy(gearDown = true), 0))
        }
    }

    @Test fun handleChangesImmediatelyWithNoWaitForLegsOrCommands() {
        val fullyDown = sample.copy(gearNose = 1f, gearLeft = 1f, gearRight = 1f)
        val fullyUp = sample.copy(gearNose = 0f, gearLeft = 0f, gearRight = 0f)
        assertEquals(GearIndication.UP, GearIndication.read(fullyDown, 0))
        assertEquals(GearIndication.DOWN, GearIndication.read(fullyUp.copy(gearDown = true), 0))
    }

    @Test fun stopsShowingEitherPositionWhenGuardFails() {
        for (down in listOf(true, false)) {
            val packet = sample.copy(gearDown = down)
            assertEquals(if (down) GearIndication.DOWN else GearIndication.UP, GearIndication.read(packet, 499))
            for (age in listOf(-1L, 500L, 1000L))
                assertEquals(GearIndication.UNKNOWN, GearIndication.read(packet, age))
            for (invalid in listOf(null, packet.copy(aircraft = 3), packet.copy(systemFlags = 0),
                    packet.copy(engineFlags = Protocol.ENGINE_MODEL_MISMATCH))) {
                assertEquals(GearIndication.UNKNOWN, GearIndication.read(invalid, 0))
            }
        }
    }
}
