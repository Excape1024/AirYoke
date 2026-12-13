package com.airyoke

import android.annotation.SuppressLint
import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import com.airyoke.core.AxisMapping
import com.airyoke.core.SimulatorPanel
import com.airyoke.core.GroundProfile
import com.airyoke.core.TouchSteering
import com.airyoke.ui.GroundSettings
import com.airyoke.core.ControlOutput
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.airyoke.core.ProfileKey
import com.airyoke.ui.ControlSettingsDialog
import com.airyoke.ui.TrimDisplay
import com.airyoke.ui.GearIndication
import android.content.res.ColorStateList
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.airyoke.core.Attitude
import com.airyoke.core.AuxiliaryRequest
import com.airyoke.core.ControlContinuity
import com.airyoke.core.ThrottleMonitor
import com.airyoke.core.AutopilotDisconnectRequest
import com.airyoke.core.ControlPipeline
import com.airyoke.core.ThrottleState
import com.airyoke.core.AircraftType
import com.airyoke.core.EngineFeedback
import com.airyoke.core.FbwHandles
import com.airyoke.core.GenericThrottle
import com.airyoke.core.GenericFlaps
import com.airyoke.databinding.ActivityMainBinding
import com.airyoke.link.AuxControls
import com.airyoke.link.LinkManager
import com.airyoke.link.Protocol
import com.airyoke.model.CalibrationStore
import com.airyoke.sensor.AttitudeProvider
import com.airyoke.ui.AxisSliderView
import kotlin.math.abs
import kotlin.math.roundToInt

/** 所有操作状态在主线程更新，网络线程读取不可变快照。 */
class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var store: CalibrationStore
    private lateinit var sensor: AttitudeProvider
    private lateinit var link: LinkManager
    private val pipeline = ControlPipeline()
    private val handler = Handler(Looper.getMainLooper())
    private data class Sample(val matrix: FloatArray, val at: Long)
    @Volatile private var sample: Sample? = null
    private val continuity = ControlContinuity()
    private val monitor = ThrottleMonitor()
    private var throttleStatus = ThrottleMonitor.State.IDLE
    private data class FastConfig(val reference: FloatArray?, val aileron: AxisMapping, val elevator: AxisMapping)
    @Volatile private var fastConfig = FastConfig(null, AxisMapping(), AxisMapping())
    private var lastEpoch = 0
    private var profileKey: ProfileKey? = null
    private var settingsDialog: ControlSettingsDialog? = null
    private var showManualTrim = false
    private var displayedGear: GearIndication? = null
    @Volatile private var status = LinkManager.Status()
    private var telemetry: Protocol.Telemetry? = null
    private var receivedAt = 0L
    private val throttleState = ThrottleState()
    private val throttleState2 = ThrottleState()
    private val genericThrottle = GenericThrottle()
    private val generic get() = aircraft == AircraftType.GENERIC
    private val fbw get() = aircraft == AircraftType.FLYBYWIRE
    private val f18 get() = aircraft == AircraftType.F18
    private val standard get() = generic || f18
    private val panel = SimulatorPanel()
    private val groundSettings by lazy { GroundSettings(prefs) }
    private var groundProfile = GroundProfile()
    private var flapPositions = 0
    private var aircraft = AircraftType.INIBUILDS
    private val autopilotDisconnect = AutopilotDisconnectRequest()
    private var rudder = 0f
    private var takeover = false
    private var yoke = true
    private var brake = false
    private var clUntil = 0L
    private val cl = 25f / 45f
    private val flex = 35f / 45f
    private var sync = false
    private val spoilers = AuxiliaryRequest<Float>("减速板") { target, actual -> abs(actual - target) < .035f }
    private val flaps = AuxiliaryRequest<Int>("襟翼")
    private val arm = AuxiliaryRequest<Boolean>("预位")
    private val parking = AuxiliaryRequest<Boolean>("驻车")
    private val auxiliary = listOf(spoilers, flaps, arm, parking)
    private val prefs by lazy { getSharedPreferences("airyoke.controls.v4", MODE_PRIVATE) }
    private val tick = object : Runnable {
        override fun run() { publish(); render(); handler.postDelayed(this, 20) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        store = CalibrationStore(this)
        yoke = store.loadYokeEngaged()
        aircraft = AircraftType.fromId(prefs.getInt("aircraft.v5", AircraftType.GENERIC.wireId))
        if (!f18) pipeline.calibration.restore(store.loadCalibration())
        loadControlProfile()
        sensor = AttitudeProvider(this) { m, sampledAt ->
            sample = Sample(m.copyOf(), sampledAt)
            val config = fastConfig
            val reference = config.reference
            val euler = if (reference == null) Attitude.Euler(0f, 0f, 0f) else Attitude.relative(reference, m)
            val axes = Attitude.toControlAxes(euler)
            if (::link.isInitialized) link.submitAttitude(ControlOutput(config.aileron.apply(axes.aileronDeg),
                config.elevator.apply(axes.elevatorDeg), 0f, 0f), sampledAt)
        }
        link = LinkManager(this, bluetoothAddress = { prefs.getString("bluetooth.address", null) },
            onStatus = { status = it })
        setup()
    }
    private fun now() = SystemClock.elapsedRealtime()
    private fun live(): Boolean = status.ready && status.epoch == lastEpoch && link.epoch == lastEpoch &&
        link.feedback != null && now() - receivedAt in 0L..1499L && telemetry?.aircraft == aircraft.wireId &&
        telemetry?.systemFlags?.and(1) == 1 && (!f18 || telemetry?.let { SimulatorPanel.matches(it) } == true)
    private fun toast(text: String) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show() }
    private fun controlReady(): Boolean {
        val packet = telemetry ?: return false
        if (!live() || now() - receivedAt >= 500 ||
            packet.systemFlags and Protocol.SYSTEM_THROTTLE_REARM != 0) return false
        return generic || (EngineFeedback.leversValid(packet, aircraft.wireId, now() - receivedAt) &&
            EngineFeedback.fresh(packet, aircraft.wireId, now() - receivedAt, Protocol.ENGINE_CONTROL_READY))
    }

    private fun resetInputs() {
        panel.clear()
        stopThrottle()
        rudder = 0f
        brake = false
        binding.brakeButton.isPressed = false
        binding.rudderSlider.release(notify = false)
        binding.spoilerSlider.release(notify = false)
        binding.flapsSlider.release(notify = false)
        autopilotDisconnect.cancel()
        auxiliary.forEach { it.cancel() }
    }

    private fun stopThrottle() {
        takeover = false; clUntil = 0
        monitor.reset()
        throttleStatus = ThrottleMonitor.State.IDLE
        genericThrottle.release()
        sync = true; binding.throttleTakeover.isChecked = false; sync = false
        binding.throttleSlider.release(notify = false)
        if (throttleState.target < 0) throttleState.request(0f)
        updateTakeover()
    }

    private fun loadControlProfile() {
        val key = ProfileKey(aircraft.wireId, store.profiles.selected(aircraft.wireId))
        if (profileKey != null && profileKey != key) {
            pipeline.calibration.clear()
            if (!f18) store.saveCalibration(null)
            if (!f18 || store.loadCalibration("f18." + key.grip) == null) toast("配置已切换，请重新校准")
        }
        profileKey = key
        if (f18) {
            groundProfile = groundSettings.load(key.grip)
            pipeline.calibration.restore(store.loadCalibration("f18." + key.grip))
        }
        val profile = store.profiles.load(key)
        pipeline.aileronMapping = profile.aileron
        pipeline.elevatorMapping = profile.elevator
    }

    private fun selectAircraft(selected: AircraftType) {
        if (selected == aircraft) return
        resetInputs()
        aircraft = selected
        loadControlProfile()
        telemetry = null; receivedAt = 0
        throttleState.reset(); throttleState2.reset()
        binding.throttleSlider.setValueSilently(0f)
        prefs.edit().putInt("aircraft.v5", aircraft.wireId).apply()
        configureDetents(); publish(); render()
    }

    private fun chooseAircraft() {
        AlertDialog.Builder(this).setTitle("选择正在飞行的机模")
            .setSingleChoiceItems(AircraftType.entries.map { it.title }.toTypedArray(), aircraft.ordinal) { dialog, index ->
                selectAircraft(AircraftType.entries[index]); dialog.dismiss()
            }.setNegativeButton("取消", null).show()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setup() {
        binding.throttleSlider.apply {
            label = "杆位①"; reverseDetentFraction = .18f; releaseNegativeToZero = true
            feedbackMode = true; requireDrag = true
            onValueChanged = {
                val reverseReady = generic || EngineFeedback.fresh(telemetry, aircraft.wireId, now() - receivedAt, Protocol.ENGINE_REVERSE_READY)
                val target = if (it < 0 && !reverseReady) 0f else it
                if (target != it) {
                    setValueSilently(target)
                    toast("反推未就绪：请在飞机 EFB 启用并校准双轴反推")
                }
                throttleState.request(target)
                if (standard && takeover) genericThrottle.move()
                publish()
            }
        }
        configureDetents()
        binding.rudderSlider.apply {
            orientation = AxisSliderView.Orientation.HORIZONTAL; bipolar = true; autoCenter = true
            label = "方向舵"; onValueChanged = { rudder = it; publish() }
        }
        binding.spoilerSlider.apply {
            label = "减速板"; reversed = true; showScale = true
            onValueChanged = {
                requestAux(spoilers, it)
            }
        }
        binding.flapsSlider.apply {
            label = "襟翼"; reversed = true; discrete = true
            stops = listOf(0f to "0", .25f to "1", .5f to "2", .75f to "3", 1f to "全")
            onValueChanged = {
                if (!standard || GenericFlaps.available(flapPositions)) {
                    requestAux(flaps, if (standard) GenericFlaps.index(it, flapPositions) else (it * 4).roundToInt())
                }
            }
        }
        binding.yokeEngaged.isChecked = yoke
        binding.yokeEngaged.setOnCheckedChangeListener { _, checked ->
            yoke = checked; store.saveYokeEngaged(checked); publish()
        }
        binding.throttleTakeover.setOnCheckedChangeListener { _, checked ->
            if (sync) return@setOnCheckedChangeListener
            if (standard) {
                if (checked && !controlReady()) {
                    stopThrottle(); toast("等待机模和模拟器回读就绪")
                    return@setOnCheckedChangeListener
                }
                takeover = checked; clUntil = 0
                if (checked) {
                    genericThrottle.arm()
                    toast("已准备手动控制，首次拖动后输出油门")
                } else {
                    genericThrottle.release()
                    binding.throttleSlider.release(notify = false)
                    if (throttleState.target < 0) throttleState.request(0f)
                }
                updateTakeover(); publish()
                return@setOnCheckedChangeListener
            }
            if (checked) {
                val t = telemetry
                if (!controlReady() || t == null || abs(t.throttlePos - t.throttlePos2) > .006f || !throttleState.takeOver()) {
                    stopThrottle()
                    toast("等待有效双杆回读；两杆需对齐后接管")
                    return@setOnCheckedChangeListener
                }
                binding.throttleSlider.setValueSilently(throttleState.target)
                clUntil = 0
            } else {
                binding.throttleSlider.release(notify = false)
                throttleState.request(cl)
                binding.throttleSlider.setValueSilently(cl)
                clUntil = now() + 800
                toast("已发送 CL 目标；自动油门由座舱控制")
            }
            takeover = checked
            updateTakeover()
            publish()
        }
        updateTakeover()
        binding.spoilerArm.setOnCheckedChangeListener { _, checked ->
            if (!sync) requestAux(arm, checked)
        }
        binding.parkingBrake.setOnCheckedChangeListener { _, checked ->
            if (!sync) requestAux(parking, checked)
        }
        binding.apDisconnectButton.setOnClickListener {
            val t = telemetry
            if (live() && t != null && t.systemFlags and Protocol.SYSTEM_AP_DISCONNECT_SUPPORTED != 0) {
                autopilotDisconnect.request(now(), t.seq)
                publish()
                render()
            } else toast("等待支持断开功能的桥接程序与飞机反馈")
        }
        binding.brakeButton.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { brake = true; v.isPressed = true; publish() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    brake = false; v.isPressed = false; publish()
                    if (event.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                }
            }
            true
        }
        binding.calibrateButton.setOnClickListener {
            val latest = sample
            if (latest != null && now() - latest.at in 0L..Protocol.SAMPLE_LIMIT_MS.toLong()) {
                pipeline.zeroHere(latest.matrix)
                store.saveCalibration(pipeline.calibration.save(), if (f18) "f18." + profileKey!!.grip else "calibration.reference")
                publish()
                toast("姿态已校准")
            }
            else toast("等待姿态传感器")
        }
        binding.settingsButton.setOnClickListener { settings() }
        binding.settingsButton.setOnLongClickListener {
            if (!f18) false else {
                groundSettings.show(this, profileKey!!.grip) { groundProfile = it }
                true
            }
        }
        binding.nwsButton.setOnClickListener {
            val mode = SimulatorPanel.mode(telemetry?.steerLimit ?: Float.NaN)
            panelRequest(if (mode == 2) 3 else 2)
        }
        binding.nwsButton.setOnLongClickListener { panelRequest(1); true }
        showGear(GearIndication.UNKNOWN)
        binding.gearButton.setOnClickListener {
            toast(getString(R.string.gear_hint, binding.gearButton.stateDescription))
        }
        binding.gearButton.setOnLongClickListener {
            panelRequest(if (telemetry?.gearDown == true) 4 else 5)
            true
        }
        binding.trimPlus.setOnClickListener { panelRequest(6) }
        binding.trimMinus.setOnClickListener { panelRequest(7) }
        binding.connectionButton.setOnClickListener { connectionSettings() }
        binding.aircraftSelector.setOnClickListener { chooseAircraft() }
    }
    private fun configureDetents() {
        listOf(binding.nwsButton, binding.gearButton).forEach {
            it.visibility = if (f18) View.VISIBLE else View.GONE
        }
        showManualTrim = TrimDisplay.visible(aircraft.wireId,
            prefs.getBoolean(TrimDisplay.KEY, TrimDisplay.DEFAULT))
        listOf(binding.trimPlus, binding.trimMinus).forEach {
            it.visibility = if (showManualTrim) View.VISIBLE else View.GONE
        }
        binding.flightText.textSize = if (f18) 11f else 18f
        binding.throttleSlider.percentLevers = f18
        binding.throttleSlider.reverseDetentFraction = if (f18) 0f else .18f
        binding.throttleSlider.feedbackMode = !generic
        binding.throttleSlider.label = if (generic) "油门目标" else "杆位①"
        binding.throttleSlider.stops = if (f18) listOf(0f to "慢车", .5f to "50%", 1f to "100%")
            else if (generic) listOf(-1f to "反推", 0f to "慢车", 1f to "满油门")
            else listOf(-1f to "反推", 0f to "慢车", cl to "CL", flex to "FLX", 1f to "TOGA")
        binding.throttleSlider.travelMap = if (f18) listOf(0f to 0f, .25f to .32f, .5f to .58f, 1f to 1f)
            else if (generic) emptyList()
            else listOf(-1f to 0f, 0f to .18f, cl to .68f, flex to .86f, 1f to 1f)
        flapPositions = 0
        val strength = prefs.getInt("snap", 1).coerceIn(0, 2)
        binding.throttleSlider.snapper.capture = listOf(.02f, .03f, .04f)[strength]
        binding.throttleSlider.snapper.release = listOf(.035f, .05f, .065f)[strength]
        binding.throttleSlider.invalidate()
        binding.aircraftSelector.text = "${aircraft.title} ▾"
    }
    private fun updateTakeover() {
        binding.throttleSlider.isEnabled = takeover && controlReady()
        binding.throttleSlider.alpha = if (takeover) 1f else .55f
    }
    private fun <T> requestAux(request: AuxiliaryRequest<T>, value: T) {
        val feedback = link.feedback ?: return
        if (!live() || feedback.epoch != lastEpoch || feedback.packet.aircraft != aircraft.wireId) return
        if (fbw) {
            val handles = FbwHandles.read(feedback.packet, now() - feedback.at)
            if ((request === flaps && handles.flaps == null) || (request === parking && handles.parking == null)) return
        }
        request.request(value, now(), feedback.packet.seq)
        publish()
    }

    private fun publish() {
        if (!::link.isInitialized) return
        val epoch = link.epoch
        val incoming = link.feedback?.takeIf { it.epoch == epoch }
        val t = now()
        val interrupted = continuity.interrupted(t, epoch)
        lastEpoch = epoch
        telemetry = incoming?.packet
        receivedAt = incoming?.at ?: 0
        if (interrupted) {
            if (takeover || clUntil > t) toast("已交还油门，请重新接管")
            resetInputs()
            throttleState.reset(); throttleState2.reset()
        }
        if (t >= clUntil) clUntil = 0
        val returning = !standard && !takeover && clUntil > t
        val wantsThrottle = (takeover && (!standard || genericThrottle.writing)) || returning
        throttleStatus = monitor.update(t, wantsThrottle, telemetry)
        if ((takeover || returning) && (!controlReady() || throttleStatus == ThrottleMonitor.State.STOPPED)) {
            stopThrottle()
            toast("油门已暂停，待反馈恢复后重新接管")
        }

        val feedback = telemetry?.takeIf { live() }
        panel.update(feedback?.takeIf { f18 && t - receivedAt < 500 }, t)
        val seq = feedback?.seq
        val echo = feedback?.echoTimestampMs ?: 0
        spoilers.update(t, seq, feedback?.spoilersPos, echo)
        arm.update(t, seq, feedback?.let { it.systemFlags and 2 != 0 }, echo)
        if (fbw) {
            val handles = FbwHandles.read(feedback, t - receivedAt)
            flaps.update(t, seq, handles.flaps, echo, handles.flapsConfirmed)
            parking.update(t, seq, handles.parking, echo, handles.parkingConfirmed)
        } else {
            flaps.update(t, seq, feedback?.flapsIndex, echo)
            parking.update(t, seq, feedback?.let { it.systemFlags and 4 != 0 }, echo)
        }
        val apAvailable = feedback != null &&
            feedback.systemFlags and Protocol.SYSTEM_AP_DISCONNECT_SUPPORTED != 0
        autopilotDisconnect.update(t, apAvailable, seq, feedback?.autopilotOn)

        fastConfig = FastConfig(pipeline.calibration.save(), pipeline.aileronMapping, pipeline.elevatorMapping)
        val attitude = sample
        val throttle = if (clUntil > t) cl else throttleState.target
        val output = if (attitude != null) pipeline.update(attitude.matrix, rudder, throttle)
            else ControlOutput(0f, 0f, rudder, throttle)
        val steeringReady = f18 && feedback != null && t - receivedAt < 500
        // A slider has its own midpoint: a missing sensor reference cannot make it invalid.
        val touch = TouchSteering.read(rudder, binding.rudderSlider.isEngaged,
            !f18 || steeringReady, if (f18) groundProfile else null)
        val mapped = output.copy(rudder = touch.rudder)
        val action = if (steeringReady) panel.send(t) else 0
        link.submit(mapped, pipeline.calibration.isCalibrated && (!f18 || steeringReady),
            (takeover && (!standard || genericThrottle.writing)) || clUntil > t,
            AuxControls(brake, parking.outgoing(t), arm.outgoing(t), spoilers.outgoing(t), flaps.outgoing(t),
                autopilotDisconnect = apAvailable && autopilotDisconnect.shouldSend(t),
                touchRudder = touch.active, steering = touch.wheel,
                steeringMode = if (f18) groundProfile.route else 0, command = action,
                commandId = if (action == 0) 0 else panel.serial), aircraft.wireId,
            yoke && attitude != null && t - attitude.at in 0L..Protocol.SAMPLE_LIMIT_MS.toLong(), t, epoch)
    }

    private fun render() {
        val axes = Attitude.toControlAxes(pipeline.lastEuler)
        binding.attitudeIndicator.calibrated = pipeline.calibration.isCalibrated
        binding.attitudeIndicator.rollDeg = -axes.aileronDeg
        binding.attitudeIndicator.pitchDeg = -axes.elevatorDeg
        val t = telemetry
        val valid = live() && t != null
        val apSupported = t != null && t.systemFlags and Protocol.SYSTEM_AP_DISCONNECT_SUPPORTED != 0
        binding.apDisconnectButton.isEnabled = valid && apSupported
        binding.apDisconnectButton.text = getString(when {
            !valid -> R.string.ap_disconnect_unavailable
            !apSupported -> R.string.ap_disconnect_upgrade
            autopilotDisconnect.status == AutopilotDisconnectRequest.Status.WAITING -> R.string.ap_disconnect_waiting
            t?.autopilotOn == false -> R.string.ap_disconnect_off
            autopilotDisconnect.status == AutopilotDisconnectRequest.Status.UNCONFIRMED -> R.string.ap_disconnect_unconfirmed
            else -> R.string.ap_disconnect
        })
        val elapsed = now() - receivedAt
        val leverValid = valid && !generic && EngineFeedback.leversValid(t, aircraft.wireId, elapsed)
        val n1Valid = valid && !generic && EngineFeedback.n1Valid(t, aircraft.wireId, elapsed)
        val mismatch = t != null && (t.aircraft != aircraft.wireId || !generic && t.engineFlags and Protocol.ENGINE_MODEL_MISMATCH != 0)
        if (mismatch) { throttleState.reset(); throttleState2.reset() }
        throttleState.receive(t?.throttlePos, leverValid)
        throttleState2.receive(t?.throttlePos2, leverValid)
        binding.throttleSlider.apply {
            feedbackValue = throttleState.actual
            feedbackValue2 = throttleState2.actual
            feedbackFresh = throttleState.feedbackFresh
            showTarget = takeover || now() < clUntil
        }
        binding.throttleTakeover.isEnabled = controlReady()
        binding.throttleTakeover.text = when {
            !takeover && now() < clUntil -> "推力 · 交还中"
            !takeover -> getString(R.string.throttle_released)
            throttleStatus == ThrottleMonitor.State.WRITING -> "推力 · 已写入"
            throttleStatus == ThrottleMonitor.State.UNVERIFIED -> "推力 · 未核实"
            throttleStatus == ThrottleMonitor.State.PENDING -> "推力 · 等确认"
            else -> "推力 · 待拖动"
        }
        updateTakeover()
        val engineStatus = when {
            generic -> "通用模式 · 油门不同步 · 反推以机型支持为准"
            mismatch -> getString(R.string.status_check_aircraft)
            !leverValid -> getString(R.string.status_wait_throttle)
            !n1Valid -> getString(R.string.status_wait_engine)
            f18 -> ""
            t!!.engineFlags and Protocol.ENGINE_REVERSE_READY == 0 -> getString(R.string.status_reverse_unavailable)
            else -> ""
        }
        binding.engineText.text = if (generic) "$engineStatus\n${if (takeover && !genericThrottle.writing) "等待首次拖动油门" else "显示手机目标；不提供专用双杆与 N1 回读"}"
        else if (n1Valid)
            "N1① ${String.format(java.util.Locale.ROOT, "%.1f", t!!.n1Left)}%   N1② ${String.format(java.util.Locale.ROOT, "%.1f", t.n1Right)}%" + if (engineStatus.isEmpty()) "" else "\n$engineStatus"
            else "N1① —   N1② —\n$engineStatus"
        binding.statusText.text = when {
            status.ready && yoke && (sample?.let { now() - it.at > Protocol.SAMPLE_LIMIT_MS } != false) -> "姿态数据过期 · 体感输出已停止"
            valid -> getString(if (pipeline.calibration.isCalibrated) R.string.status_connected else R.string.status_calibrate)
            status.ready -> getString(R.string.status_wait_simulator)
            else -> status.remote ?: getString(R.string.status_wait_computer)
        }
        val count = if (!standard) 5 else if (valid && t.aircraft == aircraft.wireId) t.flapsCount else 0
        if (count != flapPositions) {
            flapPositions = count
            flaps.cancel()
            binding.flapsSlider.stops = if (GenericFlaps.available(count))
                (0 until count).map { GenericFlaps.fraction(it, count) to if (it == count - 1) "全" else it.toString() }
            else listOf(0f to "收起", 1f to "全")
        }
        val handles = if (fbw) FbwHandles.read(t?.takeIf { valid }, elapsed) else null
        val flapReady = valid && GenericFlaps.available(count) && (!fbw || handles?.flaps != null)
        val parkReady = valid && (!fbw || handles?.parking != null)
        if (!valid && binding.spoilerSlider.isEngaged) binding.spoilerSlider.release(notify = false)
        if (!flapReady && binding.flapsSlider.isEngaged) binding.flapsSlider.release(notify = false)
        binding.spoilerArm.isEnabled = valid
        binding.parkingBrake.isEnabled = parkReady
        binding.spoilerSlider.isEnabled = valid
        binding.flapsSlider.isEnabled = flapReady
        binding.flapsSlider.alpha = if (binding.flapsSlider.isEnabled) 1f else .5f
        binding.flapsSlider.label = if (standard && !GenericFlaps.available(count)) "襟翼·未就绪" else "襟翼"
        sync = true
        if (!parking.waiting) binding.parkingBrake.isChecked = parkReady && t.systemFlags and 4 != 0
        val parkLabel = when {
            !parkReady -> "驻车 · —"
            fbw && parking.waiting -> if (binding.parkingBrake.isChecked) "待开启" else "待关闭"
            binding.parkingBrake.isChecked -> getString(R.string.parking_on)
            else -> getString(R.string.parking_off)
        }
        if (binding.parkingBrake.text != parkLabel) binding.parkingBrake.text = parkLabel
        sync = false
        if (valid) {
            if (!f18) binding.flightText.text = "${t.airspeedKt.roundToInt()} kt   ·   ${t.altitudeFt.roundToInt()} ft"
            if (!binding.spoilerSlider.isEngaged && !spoilers.waiting)
                binding.spoilerSlider.setValueSilently(t.spoilersPos)
            // 松手后主滑块跟随座舱，待确认的目标只出现在状态栏。
            if (flapReady && !binding.flapsSlider.isEngaged && (fbw || !flaps.waiting))
                binding.flapsSlider.setValueSilently(GenericFlaps.fraction(t.flapsIndex, flapPositions))
            sync = true
            if (!arm.waiting) binding.spoilerArm.isChecked = t.systemFlags and 2 != 0
            sync = false
            val time = now()
            val failed = auxiliary.any { it.failed(time) }
            val pending = auxiliary.any { it.waiting }
            if (!f18 || failed || pending) binding.feedbackText.text = when {
                fbw && t.systemFlags and Protocol.SYSTEM_FBW_HANDLES == 0 -> "请使用 2.3.5 电脑桥接"
                fbw && mismatch -> "请核对 A32NX 机模"
                failed -> auxiliary.filter { it.failed(time) }.joinToString("、") { it.label } + "未确认 · 请重试"
                fbw && (flaps.waiting || parking.waiting) -> listOfNotNull(
                    flaps.outgoing(time)?.let { "襟翼 ${handles?.flaps ?: "—"} → $it" },
                    parking.outgoing(time)?.let { if (it) "驻车开" else "驻车关" }
                ).joinToString(" · ") + " 待确认"
                pending -> auxiliary.filter { it.waiting }.joinToString("、") { it.label } + "等待回读"
                fbw && (!flapReady || !parkReady) -> "等待" +
                    listOfNotNull("襟翼".takeUnless { flapReady }, "驻车".takeUnless { parkReady }).joinToString("、") + "手柄回读"
                else -> "${if (t.autopilotOn) "AP  " else ""}${if (t.autothrottleOn) "A/THR  " else ""}襟翼 ${t.flapsIndex} · 板 ${(t.spoilersPos * 100).roundToInt()}%"
            }
        } else {
            binding.flightText.setText(R.string.empty_flight)
            binding.feedbackText.text = "${if (brake) "刹车按下" else ""}  无有效模拟器回读"
        }
        if (f18) renderPanel(t?.takeIf { valid && elapsed < 500 }, mismatch)
    }

    private fun panelRequest(code: Int) {
        val packet = telemetry
        if (!f18 || !live() || now() - receivedAt >= 500 || packet == null ||
            !panel.request(code, packet, now())) {
            toast(if (code == 4) "当前状态不允许收起起落架" else "请核对机模、回读和上一条请求")
            return
        }
        publish()
    }

    private fun showGear(state: GearIndication) {
        if (displayedGear == state) return
        displayedGear = state
        val (fill, description) = when (state) {
            GearIndication.DOWN -> R.color.gear_down to R.string.gear_position_down
            GearIndication.UP -> R.color.gear_up to R.string.gear_position_up
            GearIndication.UNKNOWN -> R.color.cockpit_background to R.string.gear_position_unknown
        }
        val bright = state == GearIndication.DOWN
        binding.gearButton.apply {
            backgroundTintList = ColorStateList.valueOf(context.getColor(fill))
            setTextColor(context.getColor(if (bright) R.color.cockpit_background else R.color.gear_text_light))
            strokeColor = ColorStateList.valueOf(context.getColor(R.color.gear_outline))
            strokeWidth = if (state == GearIndication.UNKNOWN)
                (resources.displayMetrics.density * 1.5f).roundToInt().coerceAtLeast(1) else 0
            stateDescription = context.getString(description)
        }
    }

    private fun renderPanel(t: Protocol.Telemetry?, mismatch: Boolean) {
        fun fmt(x: Float?, digits: Int = 1) = if (x == null || !x.isFinite()) "—"
            else String.format(java.util.Locale.ROOT, "%." + digits + "f", x)
        val mode = SimulatorPanel.mode(t?.steerLimit ?: Float.NaN)
        val idle = panel.command == 0
        binding.nwsButton.isEnabled = idle && mode != 0 && t?.ground == 2 && t.gearNose >= .98f
        binding.nwsButton.text = getString(R.string.f18_nws, when (mode) { 1 -> "关"; 2 -> "普通"; 3 -> "大转角"; else -> "—" })
        binding.gearButton.isEnabled = idle && t != null && t.ground != 0
        showGear(GearIndication.read(t, now() - receivedAt))
        binding.trimPlus.isEnabled = showManualTrim && idle && t?.trimPct?.isFinite() == true
        binding.trimMinus.isEnabled = binding.trimPlus.isEnabled
        if (t == null) {
            binding.flightText.setText(R.string.empty_flight)
            binding.engineText.setText(R.string.empty_engine)
            binding.feedbackText.text = if (mismatch) "请核对模拟器机型" else "等待 F/A-18E 回读"
            return
        }
        binding.flightText.text = getString(R.string.f18_flight, fmt(t.airspeedKt, 0), fmt(t.altitudeFt, 0),
            fmt(t.verticalSpeedFpm, 0), fmt(t.mach, 2), fmt(t.aoa), fmt(t.loadG))
        val stamp = now()
        binding.feedbackText.text = when {
            panel.failed(stamp) -> "操作未确认 · 核对游戏后重试"
            !idle -> "等待游戏回读"
            abs(rudder) > .02f && groundProfile.route == 3 -> "仅方向舵 · 长按设置可打开前轮"
            abs(rudder) > .02f && t.ground == 2 && mode == 1 && binding.nwsButton.isEnabled ->
                "前轮已关 · 点左侧前轮按钮开启"
            abs(rudder) > .02f && (t.ground == 0 || t.ground == 2 && mode == 0) ->
                "等待地面或前轮状态回传"
            t.steeringStatus == 5 -> getString(R.string.f18_stopped, fmt(t.steerInput * 100, 0), fmt(t.wheelAngle))
            t.steeringStatus == 3 -> "前轮未响应 · 长按设置检查转向方式"
            t.steeringStatus == 4 -> "转向指令提交失败"
            auxiliary.any { it.waiting || it.failed(stamp) } -> binding.feedbackText.text
            showManualTrim -> getString(R.string.f18_feedback, fmt(t.wheelAngle), fmt(t.trimPct * 100), t.flapsIndex)
            else -> getString(R.string.f18_feedback_compact, fmt(t.wheelAngle), t.flapsIndex)
        }
    }

    private fun connectionSettings() {
        AlertDialog.Builder(this).setTitle("选择连接方式")
            .setItems(arrayOf("选择蓝牙电脑", "仅使用有线连接", "连接诊断")) { _, index ->
                when (index) {
                    0 -> chooseBluetooth()
                    1 -> changeConnection(null)
                    2 -> showDiagnostics()
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun changeConnection(address: String?) {
        prefs.edit().putString("bluetooth.address", address).apply()
        resetInputs()
        publish()
        link.reconnect()
        if (address == null) toast("已选择有线连接，等待 USB 网络共享或 ADB")
    }

    @SuppressLint("MissingPermission")
    private fun chooseBluetooth() {
        val permissions = arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        if (permissions.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            requestPermissions(permissions, 200); return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        val devices = adapter?.bondedDevices?.sortedBy { it.name ?: it.address }.orEmpty()
        val labels = devices.map { (it.name ?: "已配对设备") + if (it.address == prefs.getString("bluetooth.address", null)) " · 当前" else "" }
        AlertDialog.Builder(this).setTitle("选择蓝牙电脑")
            .setItems((labels + "打开系统蓝牙设置").toTypedArray()) { _, index ->
                if (index < devices.size) changeConnection(devices[index].address)
                else startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }.setNegativeButton("取消", null).show()
    }

    private fun showDiagnostics() {
        val s = status
        val channelName = when (s.channel) {
            LinkManager.Channel.NONE -> "尚未连接"
            LinkManager.Channel.BLUETOOTH -> "蓝牙"
            LinkManager.Channel.USB_TETHER_UDP -> "USB 网络共享"
            LinkManager.Channel.ADB_REVERSE_TCP -> "ADB 有线"
        }
        val flags = telemetry?.systemFlags ?: 0
        val output = when {
            !live() -> "等待模拟器回读"
            flags and Protocol.SYSTEM_THROTTLE_STATUS == 0 -> "旧桥接未提供写入状态"
            flags and Protocol.SYSTEM_THROTTLE_REARM != 0 -> "等待交还"
            flags and Protocol.SYSTEM_THROTTLE_WRITING != 0 -> "桥接已提交油门事件"
            else -> "桥接未写入"
        }
        AlertDialog.Builder(this).setTitle("连接诊断")
            .setMessage("当前通道：$channelName\n会话：${if (s.ready) "已确认" else "等待确认"}" +
                "\n发送：${s.outHz.toInt()} 帧/秒\n往返：${if (s.roundTripMs < 0) "等待测量" else "${s.roundTripMs} 毫秒"}" +
                "\n油门：$output\n\n往返时间含反馈调度。油门是否生效请核对座舱杆位。")
            .setPositiveButton("知道了", null).show()
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 200) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) chooseBluetooth()
            else toast("蓝牙需要附近设备权限；仍可使用 USB 有线连接")
        }
    }
    private fun settings() {
        if (settingsDialog != null) return
        settingsDialog = ControlSettingsDialog(this, store.profiles, aircraft.wireId,
            prefs.getInt("snap", 1), prefs.getBoolean(TrimDisplay.KEY, TrimDisplay.DEFAULT), preview = {
                val latest = sample
                if (latest == null || now() - latest.at > 500 || !pipeline.calibration.isCalibrated) null
                else Attitude.toControlAxes(pipeline.calibration.eulerFor(latest.matrix))
            }, onSave = { key, strength, showTrim ->
                val edit = prefs.edit().putInt("snap", strength)
                if (showTrim != null) edit.putBoolean(TrimDisplay.KEY, showTrim)
                edit.apply()
                selectAircraft(AircraftType.fromId(key.aircraft))
                loadControlProfile()
                configureDetents(); publish(); render()
            }, onClose = { settingsDialog = null })
        settingsDialog?.show()
    }
    override fun onResume() { super.onResume(); sensor.start(); link.start(); handler.post(tick) }
    override fun onPause() {
        settingsDialog?.dismiss()
        handler.removeCallbacks(tick)
        resetInputs()
        publish(); sensor.stop(); link.stop()
        sample = null
        telemetry = null; receivedAt = 0
        showGear(GearIndication.UNKNOWN)
        super.onPause()
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        } else if (::binding.isInitialized) {
            brake = false
            binding.brakeButton.isPressed = false
            binding.rudderSlider.release(notify = false)
            rudder = 0f
            binding.throttleSlider.release()
            publish()
        }
    }
}
