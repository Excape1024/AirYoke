package com.airyoke.ui

import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.EditText
import com.airyoke.core.*
import com.airyoke.R
import com.airyoke.ui.glass.*
import java.util.Locale
import kotlin.math.roundToInt

/** 操纵与地面配置必须显式保存。外观即时预览与持久化，切页时不重建草稿。 */
class ControlSettingsDialog(
    private val anchor: View,
    repository: ControlProfiles,
    aircraft: Int,
    snapStrength: Int,
    showTrim: Boolean,
    private val ground: GroundSettings,
    private val preview: () -> ControlAxes?,
    private val onSave: (ProfileKey, Int, Boolean?) -> Unit,
    private val onClose: () -> Unit,
    origin: android.graphics.RectF? = null,
    initial: ControlProfile? = null,
    private val advancedOnly: Boolean = false,
) {
    private val c = anchor.context
    private val draft = ProfileDraft(repository,aircraft)
    private val initialKey = draft.key
    private val groundDrafts = mutableMapOf<String,GroundProfile>()
    private val handler = Handler(Looper.getMainLooper())
    private val sheet = GlassSheet(anchor,700,356,origin = origin)
    private val root = sheet.panel
    private val controls = root.add(Panel(c),0,0,700,356)
    // 高级入口从一级设置弹窗打开时不再重复挂载「外观主题」页，仅在原生一级兜底入口保留。
    private val theme = if (advancedOnly) null else root.add(themePage(c),0,0,700,356)
    private val heading = root.label("",26,17,260,42,18.5f)
    private var themeOpen = !advancedOnly
    private var editing = false
    private var dirty = false
    private var elevator = false
    private var snap = snapStrength.coerceIn(0,2)
    private val snapText get() = listOf("吸附 · 轻","吸附 · 中","吸附 · 强")[snap]
    private val axisName get() = if (elevator) "升降舵" else "副翼"
    private val mapping get() = if (elevator) draft.profile.elevator else draft.profile.aileron
    private val curve = controls.add(AxisCurveView(c),26,124,252,196)
    private val graphTitle = controls.label("",42,134,215,22,12.5f,true)
    private val readout = controls.label("",42,285,224,25,13f)
    private val info = controls.label("",26,322,252,24,11.5f,true,true)
    private val aircraftButton = controls.pill("",24,72,146,42) {
        aircraftChoices(it,AircraftType.fromId(draft.key.aircraft)) { aircraft ->
            draft.selectAircraft(aircraft.wireId)
            dirty = true; bind()
        }
    }
    private val gripButton = controls.pill("",172,72,108,42) { grips(it) }
    private val axis = controls.add(Segments(c,listOf("副翼","升降舵"),0) {
        elevator = it==1; bind()
    },300,67,188,52)
    private val preset = controls.pill("",495,72,106,42) {
        choices(it,"手感预设",AxisPreset.entries.map { it.title },AxisPreset.matching(mapping)?.ordinal ?: -1,dropdown=true) {
            change(AxisPreset.entries[it].mapping(mapping.inverted))
        }
    }
    private val snapButton = controls.pill(snapText,605,72,77,42) { nextSnap() }
    private val maximum = controls.label("",541,121,119,21)
    private val dead = controls.label("",541,175,119,21)
    private val expo = controls.label("",541,229,119,21)
    private val sensitivity = controls.add(GlassRange(c,35,0,{ change(mapping.copy(maxAngleDeg=45f-it)) }),291,132,388,40)
    private val deadzone = controls.add(GlassRange(c,50,0,{ change(mapping.copy(deadzoneDeg=it/10f)) }),291,186,388,40)
    private val response = controls.add(GlassRange(c,100,0,{ change(mapping.copy(expo=it/100f)) }),291,240,388,40)
    private val inverted = controls.add(Droplet(c,"方向反转",false) {
        if (!editing) change(mapping.copy(inverted=it))
    },350,284,64,44)
    private val trimLabel = controls.label("手动配平",420,284,66,44)
    private val trim = controls.add(Droplet(c,c.getString(R.string.show_manual_pitch_trim),showTrim) { dirty = true },485,284,64,44)
    private val groundButton = controls.pill("地面操纵",555,285,118,42) {
        val grip = draft.key.grip
        ground.edit(it,groundDrafts[grip] ?: ground.load(grip),"暂存") {
            groundDrafts[grip] = it
            dirty = true
            info.text = "地面操纵已暂存"
        }
    }
    private val cancel = root.pill("取消",536,17,67,42) { sheet.close() }
    private val confirm = root.pill("完成",606,17,76,42,true) {
        when {
            !themeOpen -> save()
            dirty -> choices(it,"操纵参数尚未保存",listOf("保存操纵设置并关闭","放弃操纵修改并关闭","继续编辑")) {
                when (it) {
                    0 -> save()
                    1 -> sheet.close()
                    else -> { tabs?.select(0); page(false) }
                }
            }
            else -> sheet.close()
        }
    }
    private val tabs = if (advancedOnly) null else root.add(Segments(c,listOf("操纵设置","外观主题"),1) { page(it==1) },292,12,236,52)
    private val refresh = object : Runnable {
        override fun run() {
            if (!sheet.showing) return
            if (!themeOpen) updatePreview()
            handler.postDelayed(this,if (themeOpen) 250 else 50)
        }
    }
    init {
        controls.label("灵敏度",310,121,211,21,13f,true)
        controls.label("中心死区",310,175,211,21,13f,true)
        controls.label("响应曲线",310,229,211,21,13f,true)
        controls.label("反转",310,284,39,44)
        listOf(maximum,dead,expo).forEach {
            it.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        sheet.dismissed = { Palette.save(); handler.removeCallbacks(refresh); onClose() }
        if (initial != null) {
            draft.profile = initial
            dirty = true
        }
        bind(); page(!advancedOnly,false)
    }
    fun show(advanced: Boolean = false) {
        if (advanced || advancedOnly) {
            tabs?.let {
                it.select(0)
                it.visibility = View.GONE
                it.isEnabled = false
            }
            theme?.visibility = View.GONE
            page(false,false)
        }
        sheet.show()
        handler.post(refresh)
    }
    fun dismiss() { sheet.dismiss() }

    private fun nextSnap() {
        snap = (snap+1)%3
        snapButton.title = snapText
        snapButton.contentDescription = "油门$snapText"
        dirty = true
    }
    private fun grips(button: View) {
        choices(button,"握持配置",draft.grips.map { it.name } + "＋  新增握持",
            draft.grips.indexOfFirst { it.id==draft.key.grip },dropdown=true) { index ->
            if (index == draft.grips.size) addGrip(button)
            else { draft.selectGrip(draft.grips[index].id); dirty = true; bind() }
        }
    }
    private fun addGrip(button: View) {
        val add = GlassSheet(button,396,176)
        val box = add.panel
        box.label("新增握持配置",22,12,320,36,17f)
        val input = EditText(c).apply {
            hint = "例如：沙发握持"; isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(24))
            setPadding(c.px(15),0,c.px(15),0)
            setTextColor(Palette.p.ink); setHintTextColor(Palette.p.muted)
            roundFill(Palette.p.block,16)
        }
        box.add(input,20,52,356,46)
        box.pill("取消",208,114,80,42) { add.close() }
        box.pill("添加",292,114,84,42,true) {
            if (!draft.addGrip(input.text.toString())) input.error = "请输入不重复的名称"
            else { dirty=true; bind(); add.close() }
        }
        add.show()
    }
    private fun page(appearance: Boolean, animate: Boolean = true) {
        val showTheme = appearance && !advancedOnly && theme != null
        themeOpen = showTheme
        val enter: View = if (showTheme) theme!! else controls
        val leave: View? = if (showTheme) controls else theme
        leave?.animate()?.cancel(); leave?.visibility = View.GONE
        enter.visibility = View.VISIBLE
        if (animate) {
            enter.alpha = 0f; enter.translationX = c.px(if (showTheme) 14 else -14).toFloat()
            enter.animate().translationX(0f).alpha(1f).setDuration(178).start()
        }
        (cancel.parent as View).visibility = if (showTheme) View.GONE else View.VISIBLE
        heading.text = when {
            showTheme -> "外观与主题"
            advancedOnly -> "高级操纵设置"
            else -> "操纵设置"
        }
        confirm.strongInk = !showTheme
        confirm.title = if (showTheme) "完成" else "保存"
        if (!showTheme) updatePreview()
    }
    companion object {
        internal fun showsThemeTab(advancedOnly: Boolean): Boolean = !advancedOnly
    }
    private fun shortName() = when (AircraftType.fromId(draft.key.aircraft)) {
        AircraftType.INIBUILDS -> "A320neo V2"
        AircraftType.FLYBYWIRE -> "A32NX"
        AircraftType.GENERIC -> "通用机型"
        AircraftType.F18 -> "F/A-18E"
    }
    private fun change(m: AxisMapping) {
        if (editing) return
        dirty = true
        draft.profile = if (elevator) draft.profile.copy(elevator=m.validated())
            else draft.profile.copy(aileron=m.validated())
        bind()
    }
    private fun bind() {
        editing = true
        val a = mapping
        val f18 = TrimDisplay.available(draft.key.aircraft)
        val visibility = if (f18) View.VISIBLE else View.GONE
        trim.visibility = visibility; trimLabel.visibility = visibility
        (groundButton.parent as View).visibility = visibility
        info.text = when {
            draft.key!=initialKey -> "切换配置后请重新校准"
            draft.key.grip in groundDrafts -> "地面操纵已暂存"
            else -> ""
        }
        aircraftButton.title = shortName()+"  ▾"
        gripButton.title = draft.grips.first { it.id==draft.key.grip }.name.let { if (it.length>6) it.take(5)+"…" else it }+"  ▾"
        graphTitle.text = "$axisName · 计算舵量"
        preset.title = (AxisPreset.matching(a)?.title ?: "自定义")+"  ▾"
        snapButton.contentDescription = "油门$snapText"
        sensitivity.progress = (45-a.maxAngleDeg).roundToInt()
        deadzone.progress = (a.deadzoneDeg*10).roundToInt()
        response.progress = (a.expo*100).roundToInt()
        inverted.isChecked = a.inverted
        maximum.text = "${a.maxAngleDeg.roundToInt()}° 满舵"
        dead.text = String.format(Locale.ROOT,"%.1f°",a.deadzoneDeg)
        expo.text = "${response.progress}%"
        sensitivity.contentDescription = c.getString(R.string.axis_sensitivity,a.maxAngleDeg.roundToInt())
        deadzone.contentDescription = "中心死区，${dead.text}"
        response.contentDescription = c.getString(R.string.axis_curve,response.progress)
        curve.mapping = a
        editing = false
        updatePreview()
    }
    private fun updatePreview() {
        val axes = if (initialKey==draft.key) preview() else null
        val angle = if (elevator) axes?.elevatorDeg else axes?.aileronDeg
        curve.angle = angle
        val text = if (angle==null) "等待校准"
            else String.format(Locale.ROOT,"倾角  %+.1f°    →    %+.0f%%",angle,mapping.apply(angle)*100)
        if (readout.text.toString()!=text) readout.text = text
    }
    private fun save() {
        draft.save()
        groundDrafts.forEach { (grip,value) -> ground.save(grip,value) }
        onSave(draft.key,snap,trim.isChecked.takeIf { TrimDisplay.available(draft.key.aircraft) })
        sheet.close()
    }
}
