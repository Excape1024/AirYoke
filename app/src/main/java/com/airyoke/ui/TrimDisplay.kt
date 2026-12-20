package com.airyoke.ui

import com.airyoke.core.AircraftType

/** Display only. This preference must never change the simulator's trim state. */
internal object TrimDisplay {
    const val KEY = "ui.f18.showManualPitchTrim"
    const val DEFAULT = false
    fun available(aircraft: Int) = aircraft == AircraftType.F18.wireId
    fun visible(aircraft: Int, optedIn: Boolean = DEFAULT) = available(aircraft) && optedIn
}
