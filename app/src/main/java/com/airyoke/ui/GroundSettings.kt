package com.airyoke.ui

import android.content.Context
import android.content.SharedPreferences
import android.widget.*
import androidx.core.content.edit
import com.airyoke.R
import androidx.appcompat.app.AlertDialog
import com.airyoke.core.GroundProfile

class GroundSettings(private val prefs: SharedPreferences) {
    fun load(grip: String): GroundProfile {
        val key = "f18.$grip."
        return GroundProfile(prefs.getInt(key+"rudder", 100), prefs.getInt(key+"wheel", 100),
            prefs.getInt(key+"dead", 2), prefs.getInt(key+"curve", 20), prefs.getInt(key+"route", 0).coerceIn(0, 3))
    }

    fun show(context: Context, grip: String, saved: (GroundProfile) -> Unit) {
        val profile = load(grip)
        val stack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 16, 36, 16)
        }
        fun slider(name: String, low: Int, high: Int, initial: Int): SeekBar {
            val label = TextView(context)
            stack.addView(label)
            val bar = SeekBar(context).apply { min = low; max = high; progress = initial }
            fun render(value: Int) { label.text = context.getString(R.string.axis_percent, name, value) }
            render(initial)
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(v: SeekBar, p: Int, user: Boolean) = render(p)
                override fun onStartTrackingTouch(v: SeekBar) = Unit
                override fun onStopTrackingTouch(v: SeekBar) = Unit
            })
            stack.addView(bar)
            return bar
        }
        val rudder = slider("方向舵灵敏度", 25, 200, profile.rudderGain)
        val wheel = slider("前轮灵敏度", 25, 200, profile.wheelGain)
        val dead = slider("横杆死区", 0, 25, profile.deadZone)
        val curve = slider("横杆曲线", 0, 100, profile.curve)
        val route = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item,
                listOf("自动 · 根据转角回读切换", "前轮位置事件", "独立前轮轴", "仅方向舵"))
            setSelection(profile.route)
        }
        stack.addView(route)
        AlertDialog.Builder(context).setTitle("F/A-18E · 当前握持配置")
            .setView(ScrollView(context).apply { addView(stack) })
            .setNegativeButton("取消", null).setPositiveButton("保存") { _, _ ->
                val key = "f18.$grip."
                prefs.edit {
                    putInt(key+"rudder", rudder.progress)
                    putInt(key+"wheel", wheel.progress)
                    putInt(key+"dead", dead.progress)
                    putInt(key+"curve", curve.progress)
                    putInt(key+"route", route.selectedItemPosition)
                }
                saved(load(grip))
            }.show()
    }
}
