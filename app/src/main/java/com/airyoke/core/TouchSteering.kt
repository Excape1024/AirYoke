package com.airyoke.core

/** A live finger, not an attitude sample. Never arm a stale selected profile. */
data class TouchSteering(val rudder: Float, val wheel: Float) {
    val active get() = rudder != 0f || wheel != 0f
    companion object {
        fun read(raw: Float, held: Boolean, ready: Boolean, profile: GroundProfile?): TouchSteering {
            if (!held || !ready || !raw.isFinite()) return TouchSteering(0f, 0f)
            val value = raw.coerceIn(-1f, 1f)
            // Generic v8 receivers derive the wheel from the rudder. The separate
            // field only belongs to a profile with its own steering calibration.
            if (profile == null) return TouchSteering(value, 0f)
            return TouchSteering(profile.map(value, false),
                if (profile.route == 3) 0f else profile.map(value, true))
        }
    }
}
