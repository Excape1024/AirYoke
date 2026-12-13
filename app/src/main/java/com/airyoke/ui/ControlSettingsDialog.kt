package com.airyoke.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AlertDialog
import com.airyoke.R
import com.airyoke.core.*
import java.util.Locale
import kotlin.math.roundToInt

/** 可滚动的横屏设置面板，全部修改暂存，保存时一次提交。 */
class ControlSettingsDialog(
    private val context: Context,
    repository: ControlProfiles,
    aircraft: Int,
    snapStrength: Int,
    showTrim: Boolean,
    private val preview: () -> ControlAxes?,
    private val onSave: (ProfileKey, Int, Boolean?) -> Unit,
    private val onClose: () -> Unit,
) {
    private val draft = ProfileDraft(repository, aircraft)
    private val handler = Handler(Looper.getMainLooper())
    private var binding = false
    private var addDialog: AlertDialog? = null
    private val aircraftPicker = Spinner(context)
    private val gripPicker = Spinner(context)
    private val strengthPicker = Spinner(context)
    private val trimOption = CheckBox(context).apply {
        setText(R.string.show_manual_pitch_trim)
        isChecked = showTrim
        textSize = 14f
    }
    private val aileron = AxisEditor("副翼") { draft.profile = draft.profile.copy(aileron = it) }
    private val elevator = AxisEditor("升降舵") { draft.profile = draft.profile.copy(elevator = it) }
    private val dialog: AlertDialog
    private val refresh = object : Runnable {
        override fun run() {
            val axes = preview()
            aileron.preview(axes?.aileronDeg)
            elevator.preview(axes?.elevatorDeg)
            handler.postDelayed(this, 50)
        }
    }

    init {
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
        }
        val top = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun section(title: String, picker: Spinner): LinearLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title)); addView(picker, LinearLayout.LayoutParams(-1, dp(48)))
        }
        aircraftPicker.adapter = adapter(AircraftType.entries.map { it.title })
        aircraftPicker.setSelection(AircraftType.fromId(aircraft).ordinal)
        gripPicker.adapter = adapter(draft.grips.map { it.name })
        gripPicker.setSelection(draft.grips.indexOfFirst { it.id == draft.key.grip })
        top.addView(section("机模", aircraftPicker), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(section("握持配置", gripPicker), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(Button(context).apply {
            text = "新增"
            setOnClickListener { addGrip() }
        }, LinearLayout.LayoutParams(dp(80), dp(56)))
        body.addView(top)
        body.addView(text("倾斜预览 · 保存后生效 · 更换握持后重新校准"))
        val tabs = RadioGroup(context).apply { orientation = RadioGroup.HORIZONTAL }
        val aileronTab = RadioButton(context).apply { id = View.generateViewId(); text = "副翼" }
        val elevatorTab = RadioButton(context).apply { id = View.generateViewId(); text = "升降舵" }
        tabs.addView(aileronTab); tabs.addView(elevatorTab)
        tabs.check(aileronTab.id)
        val tabRow = LinearLayout(context).apply {
            addView(text("控制设置 · 2.3.5"), LinearLayout.LayoutParams(0, -2, 1f))
            addView(tabs)
        }
        body.addView(tabRow)
        val cards = FrameLayout(context)
        cards.addView(aileron.view, FrameLayout.LayoutParams(-1, -1))
        cards.addView(elevator.view, FrameLayout.LayoutParams(-1, -1))
        elevator.view.visibility = View.GONE
        tabs.setOnCheckedChangeListener { _, id ->
            aileron.view.visibility = if (id == aileronTab.id) View.VISIBLE else View.GONE
            elevator.view.visibility = if (id == elevatorTab.id) View.VISIBLE else View.GONE
        }
        body.addView(cards, LinearLayout.LayoutParams(-1, 0, 1f))
        strengthPicker.adapter = adapter(listOf("油门吸附：轻柔", "油门吸附：标准", "油门吸附：较强"))
        strengthPicker.setSelection(snapStrength.coerceIn(0, 2))
        // Share the existing row, leaving the editor height intact in landscape.
        val optionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(strengthPicker, LinearLayout.LayoutParams(0, -1, 1f))
            addView(trimOption, LinearLayout.LayoutParams(-2, -1))
        }
        body.addView(optionRow, LinearLayout.LayoutParams(-1, dp(48)))

        dialog = AlertDialog.Builder(context)
            .setView(body)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                draft.save()
                onSave(draft.key, strengthPicker.selectedItemPosition,
                    trimOption.isChecked.takeIf { TrimDisplay.available(draft.key.aircraft) })
            }.create()
        aircraftPicker.onItemSelectedListener = selected { index ->
            val id = AircraftType.entries[index].wireId
            if (!binding && id != draft.key.aircraft) {
                draft.selectAircraft(id)
                binding = true
                gripPicker.setSelection(draft.grips.indexOfFirst { it.id == draft.key.grip })
                binding = false
                bindEditors()
            }
        }
        gripPicker.onItemSelectedListener = selected { index ->
            if (!binding && index in draft.grips.indices && draft.grips[index].id != draft.key.grip) {
                draft.selectGrip(draft.grips[index].id)
                bindEditors()
            }
        }
        dialog.setOnDismissListener { handler.removeCallbacks(refresh); addDialog?.dismiss(); onClose() }
        bindEditors()
    }
    fun show() {
        dialog.show()
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        handler.post(refresh)
    }
    fun dismiss() = dialog.dismiss()
    private fun bindEditors() {
        trimOption.visibility = if (TrimDisplay.available(draft.key.aircraft)) View.VISIBLE else View.GONE
        aileron.bind(draft.profile.aileron)
        elevator.bind(draft.profile.elevator)
    }
    private fun addGrip() {
        val input = EditText(context).apply {
            hint = "例如：沙发握持"; isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(24))
        }
        val add = AlertDialog.Builder(context).setTitle("新增握持配置").setView(input)
            .setNegativeButton("取消", null).setPositiveButton("添加", null).create()
        add.setOnShowListener {
            add.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!draft.addGrip(input.text.toString())) {
                    input.error = "请输入不重复的名称"; return@setOnClickListener
                }
                binding = true
                gripPicker.adapter = adapter(draft.grips.map { it.name })
                gripPicker.setSelection(draft.grips.lastIndex)
                binding = false
                bindEditors(); add.dismiss()
            }
        }
        addDialog = add
        add.setOnDismissListener { addDialog = null }
        add.show()
    }
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private fun text(value: String) = TextView(context).apply { text = value; textSize = 13f; setPadding(dp(4), dp(4), dp(4), dp(4)) }
    private fun adapter(values: List<String>) = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, values)
    private fun selected(action: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = action(position)
        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
    }

    private inner class AxisEditor(title: String, private val changed: (AxisMapping) -> Unit) {
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        private var mapping = AxisMapping()
        private var syncing = false
        private var lastAngle: Float? = null
        private val presets = Spinner(context)
        private val sensitivity = SeekBar(context).apply { max = 35 }
        private val deadzone = SeekBar(context).apply { max = 50 }
        private val curve = SeekBar(context).apply { max = 100 }
        private val sensitivityLabel = text("")
        private val deadzoneLabel = text("")
        private val curveLabel = text("")
        private val reverse = CheckBox(context).apply { text = "方向反转" }
        private val graph = AxisCurveView(context)
        private val readout = text("")
        init {
            val visual = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), 0, dp(12), 0)
                addView(text("$title · 计算舵量"))
                addView(graph, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(readout)
            }
            view.addView(visual, LinearLayout.LayoutParams(0, -1, .9f))
            val controls = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            presets.adapter = adapter(AxisPreset.entries.map { it.title } + "自定义")
            controls.addView(presets, LinearLayout.LayoutParams(-1, dp(48)))
            controls.addView(sensitivityLabel); controls.addView(sensitivity, LinearLayout.LayoutParams(-1, dp(48)))
            controls.addView(deadzoneLabel); controls.addView(deadzone, LinearLayout.LayoutParams(-1, dp(48)))
            controls.addView(curveLabel); controls.addView(curve, LinearLayout.LayoutParams(-1, dp(48)))
            controls.addView(reverse, LinearLayout.LayoutParams(-1, dp(48)))
            view.addView(ScrollView(context).apply { addView(controls) }, LinearLayout.LayoutParams(0, -1, 1.1f))
            presets.onItemSelectedListener = selected { index ->
                if (!syncing && index < AxisPreset.entries.size && AxisPreset.matching(mapping)?.ordinal != index) {
                    change(AxisPreset.entries[index].mapping(mapping.inverted))
                }
            }
            fun listen(bar: SeekBar, action: (Int) -> AxisMapping) {
                bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser) change(action(progress))
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                })
            }
            listen(sensitivity) { mapping.copy(maxAngleDeg = 45f - it) }
            listen(deadzone) { mapping.copy(deadzoneDeg = it / 10f) }
            listen(curve) { mapping.copy(expo = it / 100f) }
            reverse.setOnCheckedChangeListener { _, checked -> if (!syncing) change(mapping.copy(inverted = checked)) }
        }
        fun bind(value: AxisMapping) {
            syncing = true
            mapping = value.validated()
            presets.setSelection(AxisPreset.matching(mapping)?.ordinal ?: 3)
            sensitivity.progress = (45f - mapping.maxAngleDeg).roundToInt()
            deadzone.progress = (mapping.deadzoneDeg * 10).roundToInt()
            curve.progress = (mapping.expo * 100).roundToInt()
            reverse.isChecked = mapping.inverted
            sensitivityLabel.text = context.getString(com.airyoke.R.string.axis_sensitivity, mapping.maxAngleDeg.roundToInt())
            deadzoneLabel.text = String.format(Locale.ROOT, "死区：%.1f°", mapping.deadzoneDeg)
            curveLabel.text = context.getString(com.airyoke.R.string.axis_curve, (mapping.expo * 100).roundToInt())
            sensitivity.contentDescription = sensitivityLabel.text
            deadzone.contentDescription = deadzoneLabel.text
            curve.contentDescription = curveLabel.text
            graph.mapping = mapping
            syncing = false
            preview(lastAngle)
        }
        private fun change(value: AxisMapping) { bind(value); changed(mapping) }
        fun preview(angle: Float?) {
            lastAngle = angle
            graph.angle = angle
            val value = if (angle == null) "等待姿态，请先校准"
            else String.format(Locale.ROOT, "手机倾角 %+.1f° → 输出舵量 %+.0f%%", angle, mapping.apply(angle) * 100)
            if (readout.text.toString() != value) readout.text = value
        }
    }
}
