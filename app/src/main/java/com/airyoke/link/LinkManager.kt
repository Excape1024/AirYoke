package com.airyoke.link

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.airyoke.core.ControlOutput
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread

/** 三通道共用会话与调度；只保存最新快照，退出时尽力确认释放。 */
class LinkManager(
    context: Context,
    private val bluetoothAddress: () -> String?,
    private val onTelemetry: (Protocol.Telemetry) -> Unit,
    private val onStatus: (Status) -> Unit,
) {
    enum class Channel { NONE, BLUETOOTH, USB_TETHER_UDP, ADB_REVERSE_TCP }
    data class Status(val channel: Channel = Channel.NONE, val ready: Boolean = false,
        val remote: String? = null, val outHz: Float = 0f, val sentCount: Long = 0,
        val roundTripMs: Int = -1, val epoch: Int = 0)
    private data class Submission(val output: ControlOutput = ControlOutput(0f, 0f, 0f, 0f),
        val calibrated: Boolean = false, val throttleEngaged: Boolean = false,
        val controls: AuxControls = AuxControls(), val aircraft: Int = 1,
        val yoke: Boolean = false, val sampleAt: Long = 0, val updatedAt: Long = 0, val request: Int = 0)
    private val udp = UdpLink({ peerAddress = it }, { acceptTelemetry(Channel.USB_TETHER_UDP, it) })
    private val tcp = TcpLink { acceptTelemetry(Channel.ADB_REVERSE_TCP, it) }
    private val bluetooth = BluetoothLink(context) { acceptTelemetry(Channel.BLUETOOTH, it) }
    private val generation = AtomicInteger()
    private val request = AtomicInteger()
    @Volatile private var latest = Submission()
    @Volatile private var running = false
    @Volatile private var closing = false
    @Volatile private var channel = Channel.NONE
    @Volatile private var session = 0
    @Volatile private var acknowledged = false
    @Volatile private var ackAt = 0L
    @Volatile private var ackSeq: Int? = null
    @Volatile private var roundTrip = -1
    @Volatile private var peerAddress: String? = null
    @Volatile private var writeAt = 0L
    @Volatile private var sentCount = 0L
    @Volatile private var measuredHz = 0f
    @Volatile private var needsThrottleRelease = true
    @Volatile private var releaseAcknowledged = false
    @Volatile private var releaseRequest = 0
    @Volatile private var epoch = 0
    private var senderThread: Thread? = null
    private var supervisorThread: Thread? = null
    private val sendTimes = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private val random = SecureRandom()
    private fun now() = SystemClock.elapsedRealtime()

    @Synchronized private fun acceptTelemetry(source: Channel, t: Protocol.Telemetry) {
        if (source != channel || t.ackSession != session || session == 0) return
        val previous = ackSeq
        if (previous != null && t.seq - previous <= 0) return
        ackSeq = t.seq; ackAt = now(); acknowledged = true
        sendTimes.remove(t.ackSeq)?.let { roundTrip = (now() - it).toInt() }
        if (closing && t.ackRequestId == releaseRequest) releaseAcknowledged = true
        onTelemetry(t)
    }

    @Synchronized fun start() {
        if (running && !closing) return
        val previousSupervisor = supervisorThread
        val previousSender = senderThread
        stopImmediately()
        running = true; closing = false
        val gen = generation.incrementAndGet()
        // 等旧代次真正退出后再使用共享传输对象，等待发生在后台而非界面线程。
        supervisorThread = thread(name = "link-supervisor") {
            previousSupervisor?.join(); previousSender?.join()
            if (live(gen)) {
                senderThread = thread(name = "link-sender") { senderLoop(gen) }
                supervisorLoop(gen)
            }
        }
    }
    private fun live(gen: Int) = running && generation.get() == gen
    @Synchronized private fun stopImmediately() {
        running = false; generation.incrementAndGet()
        udp.stop(); tcp.close(); bluetooth.close()
        channel = Channel.NONE; acknowledged = false
        LockSupport.unpark(senderThread)
    }
    /** 不阻塞界面；确认或到达 180ms 上限后关闭，电脑看门狗仍然独立兜底。 */
    fun stop() {
        if (!running || closing) return
        closing = true; releaseAcknowledged = false; releaseRequest = request.incrementAndGet()
        val gen = generation.get()
        LockSupport.unpark(senderThread)
        thread(name = "link-release", isDaemon = true) {
            val deadline = now() + 180
            while (live(gen) && !releaseAcknowledged && now() < deadline) Thread.sleep(5)
            synchronized(this) { if (generation.get() == gen) stopImmediately() }
        }
    }
    fun reconnect() { stopImmediately(); start() }
    @Synchronized fun submit(output: ControlOutput, calibrated: Boolean, throttleEngaged: Boolean,
        controls: AuxControls = AuxControls(), aircraft: Int = 1, yoke: Boolean = false, sampleAt: Long = 0) {
        if (!throttleEngaged) needsThrottleRelease = false
        val old = latest
        val changed = old.controls != controls || old.throttleEngaged != throttleEngaged || old.yoke != yoke
        latest = Submission(output, calibrated, throttleEngaged && !needsThrottleRelease, controls, aircraft,
            yoke, sampleAt, now(), if (changed) request.incrementAndGet() else old.request)
        if (changed || old.output.rudder != output.rudder || old.output.throttle != output.throttle)
            LockSupport.unpark(senderThread)
    }
    /** 独立传感器线程仅替换姿态，不能替界面保活油门或触控。 */
    @Synchronized fun submitAttitude(output: ControlOutput, sampleAt: Long) {
        latest = latest.copy(output = latest.output.copy(aileron = output.aileron, elevator = output.elevator), sampleAt = sampleAt)
    }

    @Synchronized private fun resetSession() {
        session = random.nextInt().let { if (it == 0) 1 else it }
        acknowledged = false; ackSeq = null; ackAt = now(); roundTrip = -1
        needsThrottleRelease = true; epoch++; sendTimes.clear()
        latest = latest.copy(throttleEngaged = false, controls = AuxControls())
    }
    private fun closeChannel() { bluetooth.close(); tcp.close(); udp.stop(); channel = Channel.NONE; acknowledged = false }
    private fun supervisorLoop(gen: Int) {
        var avoidBluetoothUntil = 0L
        try {
            while (live(gen)) {
                if (!closing && channel == Channel.NONE) {
                    resetSession()
                    if (now() >= avoidBluetoothUntil && bluetooth.connect(bluetoothAddress())) {
                        if (!live(gen)) { bluetooth.close(); return }
                        channel = Channel.BLUETOOTH; peerAddress = "已配对电脑"; ackAt = now()
                    } else {
                        if (!live(gen)) return
                        udp.start()
                        val deadline = now() + 1000
                        while (live(gen) && !udp.isReady && now() < deadline) Thread.sleep(25)
                        if (!live(gen)) return
                        if (udp.isReady) channel = Channel.USB_TETHER_UDP
                        else if (tcp.connect(400)) { channel = Channel.ADB_REVERSE_TCP; peerAddress = "ADB 有线" }
                        ackAt = now()
                    }
                }
                if (channel != Channel.NONE && (now() - ackAt > 1200 || writeAt != 0L && now() - writeAt > 200)) {
                    if (channel == Channel.BLUETOOTH) avoidBluetoothUntil = now() + 10000
                    closeChannel()
                    onStatus(Status(epoch = epoch, remote = "连接失效，正在恢复"))
                }
                onStatus(Status(channel, acknowledged, if (channel == Channel.NONE) bluetooth.message else peerAddress,
                    measuredHz, sentCount, roundTrip, epoch))
                Thread.sleep(50)
            }
        } catch (e: Exception) { Log.e("LinkManager", "连接管理异常", e); if (live(gen)) stopImmediately() }
    }

    private fun senderLoop(gen: Int) {
        val packet = ByteArray(Protocol.STATE_SIZE)
        var seq = 0
        var activeSession = 0
        var policy = SendPolicy()
        var rateAt = now(); var rateCount = 0
        while (live(gen)) {
            val active = channel
            val currentSession = session
            val time = now()
            if (currentSession != activeSession) { activeSession = currentSession; policy = SendPolicy() }
            if (active != Channel.NONE) {
                val snapshot = latest
                val controlAge = (time - snapshot.updatedAt).coerceIn(0, 65535).toInt()
                val sampleAge = (time - snapshot.sampleAt).coerceIn(0, 65535).toInt()
                val release = closing || controlAge > 200
                val probe = !acknowledged
                var flags = snapshot.aircraft shl 3
                if (snapshot.calibrated) flags = flags or Protocol.FLAG_CALIBRATED
                if (probe) flags = flags or Protocol.FLAG_LINK_PROBE
                else if (release) flags = flags or Protocol.FLAG_RELEASE
                else {
                    if (snapshot.yoke && sampleAge <= 100) flags = flags or Protocol.FLAG_YOKE_ENABLED
                    if (snapshot.throttleEngaged && !needsThrottleRelease) flags = flags or Protocol.FLAG_THROTTLE_ENGAGED
                }
                val neutral = probe || release
                val state = Protocol.State(seq, flags,
                    if (neutral || flags and Protocol.FLAG_YOKE_ENABLED == 0) 0 else Protocol.axisToWire(snapshot.output.elevator),
                    if (neutral || flags and Protocol.FLAG_YOKE_ENABLED == 0) 0 else Protocol.axisToWire(snapshot.output.aileron),
                    if (neutral) 0 else Protocol.axisToWire(snapshot.output.rudder),
                    if (neutral || flags and Protocol.FLAG_THROTTLE_ENGAGED == 0) 0 else Protocol.axisToWire(snapshot.output.throttle),
                    if (neutral) 0 else snapshot.controls.buttons, if (neutral) 0 else snapshot.controls.aux,
                    time.toInt(), currentSession, sampleAge, controlAge,
                    if (closing) releaseRequest else snapshot.request)
                if (policy.due(state, time)) {
                    Protocol.encodeState(state, packet)
                    writeAt = time
                    sendTimes[state.seq] = time
                    val sent = when (active) {
                        Channel.BLUETOOTH -> bluetooth.send(packet)
                        Channel.USB_TETHER_UDP -> udp.send(packet, packet.size)
                        Channel.ADB_REVERSE_TCP -> tcp.send(packet, packet.size)
                        Channel.NONE -> false
                    }
                    writeAt = 0
                    if (sent) { policy.sent(state, time); seq++; sentCount++; rateCount++ }
                    sendTimes.entries.removeIf { time - it.value > 1500 }
                }
            }
            if (time - rateAt >= 1000) { measuredHz = rateCount * 1000f / (time - rateAt); rateAt = time; rateCount = 0 }
            LockSupport.parkNanos(2_000_000)
        }
    }
}
