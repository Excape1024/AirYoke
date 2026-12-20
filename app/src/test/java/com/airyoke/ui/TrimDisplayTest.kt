package com.airyoke.ui

import com.airyoke.core.AircraftType
import org.junit.Assert.*
import org.junit.Test

class TrimDisplayTest {
    @Test fun cleanPanelByDefault() {
        assertFalse(TrimDisplay.DEFAULT)
        AircraftType.entries.forEach { assertFalse(TrimDisplay.visible(it.wireId)) }
    }

    @Test fun userCanRestoreAndHideManualPitchTrim() {
        val id = AircraftType.F18.wireId
        assertTrue(TrimDisplay.available(id))
        assertTrue(TrimDisplay.visible(id, true))
        assertFalse(TrimDisplay.visible(id, false))
    }

    @Test fun anOptInNeverSpillsOverToOtherProfiles() {
        val others = AircraftType.entries.filterNot { it == AircraftType.F18 }.map { it.wireId }
        for (id in others + listOf(0, -1, 255)) {
            assertFalse(TrimDisplay.available(id))
            assertFalse(TrimDisplay.visible(id, true))
        }
    }
}
