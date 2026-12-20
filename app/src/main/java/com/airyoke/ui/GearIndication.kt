package com.airyoke.ui

import com.airyoke.core.SimulatorPanel
import com.airyoke.link.Protocol

/** Show only the simulator's GEAR HANDLE POSITION (v8 byte 32).
 * This is not an indication of leg movement, extension or lock. */
internal enum class GearIndication {
    DOWN, UP, UNKNOWN;

    companion object {
        fun read(t: Protocol.Telemetry?, ageMs: Long): GearIndication {
            if (t == null || ageMs !in 0L..499L || !SimulatorPanel.matches(t)) return UNKNOWN
            return if (t.gearDown) DOWN else UP
        }
    }
}
