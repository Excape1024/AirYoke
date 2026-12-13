package com.airyoke.model

import android.content.Context
import androidx.core.content.edit
import com.airyoke.core.Mat3
import com.airyoke.core.AxisMapping
import com.airyoke.core.ControlProfile
import com.airyoke.core.ControlProfiles
import com.airyoke.core.ProfileStorage

/** 保存体感零点及方向设置。油门卡位使用主界面的独立机型设置。 */
class CalibrationStore(context: Context) {
    private val prefs = context.getSharedPreferences("airyoke.settings", Context.MODE_PRIVATE)
    private val profilePrefs = context.getSharedPreferences("airyoke.profiles.v1", Context.MODE_PRIVATE)
    val profiles = ControlProfiles(object : ProfileStorage {
        override fun read(key: String): String? = profilePrefs.getString(key, null)
        override fun write(values: Map<String, String>) {
            profilePrefs.edit { values.forEach { (key, value) -> putString(key, value) } }
        }
    }, ControlProfile(
        AxisMapping(inverted = loadInvertAileron()),
        AxisMapping(inverted = loadInvertElevator()),
    ))
    fun loadCalibration(key: String = "calibration.reference"): FloatArray? {
        val parts = prefs.getString(key, null)?.split(',') ?: return null
        if (parts.size != Mat3.SIZE) return null
        val values = FloatArray(Mat3.SIZE)
        for (i in parts.indices) {
            values[i] = parts[i].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        }
        return values
    }
    fun saveCalibration(reference: FloatArray?, key: String = "calibration.reference") {
        prefs.edit {
            if (reference == null || reference.size != Mat3.SIZE) remove(key)
            else putString(key, reference.joinToString(","))
        }
    }
    fun loadInvertAileron() = prefs.getBoolean("axis.aileron.inverted", true)
    fun saveInvertAileron(value: Boolean) = prefs.edit { putBoolean("axis.aileron.inverted", value) }
    fun loadInvertElevator() = prefs.getBoolean("axis.elevator.inverted", true)
    fun saveInvertElevator(value: Boolean) = prefs.edit { putBoolean("axis.elevator.inverted", value) }
    fun loadYokeEngaged() = prefs.getBoolean("yoke.engaged", true)
    fun saveYokeEngaged(value: Boolean) = prefs.edit { putBoolean("yoke.engaged", value) }
}
