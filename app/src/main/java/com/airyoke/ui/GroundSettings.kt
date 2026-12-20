package com.airyoke.ui

import android.view.View
import com.airyoke.R
import com.airyoke.ui.glass.*
import android.content.SharedPreferences
import androidx.core.content.edit
import com.airyoke.core.GroundProfile

class GroundSettings(private val prefs: SharedPreferences) {
    fun load(grip: String): GroundProfile {
        val key = "f18.$grip."
        return GroundProfile(prefs.getInt(key+"rudder", 100), prefs.getInt(key+"wheel", 100),
            prefs.getInt(key+"dead", 2), prefs.getInt(key+"curve", 20), prefs.getInt(key+"route", 0).coerceIn(0, 3))
    }

    fun save(grip: String, value: GroundProfile) {
        val key = "f18.$grip."
        prefs.edit {
            putInt(key+"rudder",value.rudderGain)
            putInt(key+"wheel",value.wheelGain)
            putInt(key+"dead",value.deadZone)
            putInt(key+"curve",value.curve)
            putInt(key+"route",value.route)
        }
    }

    fun edit(anchor: View, initial: GroundProfile, action: String, saved: (GroundProfile) -> Unit) {
        val sheet = GlassSheet(anchor,560,304)
        val panel = sheet.panel
        var draft = initial
        panel.label("F/A-18E · 地面操纵",24,18,292,40,18f)
        panel.pill("取消",374,16,78,42) { sheet.close() }
        panel.pill(action,457,16,82,42,true) { saved(draft); sheet.close() }
        fun slider(x: Int, y: Int, title: String, low: Int, high: Int, start: Int, applyValue: (Int) -> Unit) {
            val label = panel.label(anchor.context.getString(R.string.axis_percent,title,start),x,y,230,25,13f,true)
            val bar = GlassRange(anchor.context,high-low,start-low,{
                val value = low+it
                label.text = anchor.context.getString(R.string.axis_percent,title,value)
                applyValue(value)
            })
            bar.contentDescription = title
            panel.add(bar,x-15,y+18,261,40)
        }
        slider(30,75,"方向舵灵敏度",25,200,initial.rudderGain) { draft=draft.copy(rudderGain=it) }
        slider(298,75,"前轮灵敏度",25,200,initial.wheelGain) { draft=draft.copy(wheelGain=it) }
        slider(30,145,"横杆死区",0,25,initial.deadZone) { draft=draft.copy(deadZone=it) }
        slider(298,145,"横杆曲线",0,100,initial.curve) { draft=draft.copy(curve=it) }
        panel.label("转向方式",30,211,234,24,13f,true)
        panel.add(Segments(anchor.context,listOf("自动","前轮位置事件","独立前轮轴","仅方向舵"),initial.route) {
            draft=draft.copy(route=it)
        },24,231,512,55)
        sheet.show()
    }
}
