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
    private val onStatus: (Status) -> Unit,
) {
    enum class Channel { NONE, BLUETOOTH, USB_TETHER_UDP, ADB_REVERSE_TCP }
    data class Status(val channel: Channel = Channel.NONE, val ready: Boolean = false,
        val remote: String? = null, val outHz: Float = 0f, val sentCount: Long = 0,
        val roundTripMs: Int = -1, val epoch: Int = 0)
    data class Feedback(val packet: Protocol.Telemetry, val at: Long, val epoch: Int)
    @Volatile var feedback: Feedback? = null
        private set
    private data class Submission(val output: ControlOutput = ControlOutput(0f, 0f, 0f, 0f),
        val calibrated: Boolean = false, val throttleEngaged: Boolean = false,
        val controls: AuxControls = AuxControls(), val aircraft: Int = 1,
        val yoke: Boolean = false, val sampleAt: Long = 0, val updatedAt: Long = 0, val request: Int = 0)
    // 一次物理连接对应一个独立的传输对象。线程退出时即便发生竞态也碰不到后继连接。
    private class Route(val channel: Channel, val name: String, val connected: () -> Boolean,
        val write: (ByteArray) -> Boolean, val close: () -> Unit) {
        var writingSince = -1L
        var sendFailed = false
        var activeSince = -1L
    }

    private val appContext = context.applicationContext
    private val generation = AtomicInteger()
    private val request = AtomicInteger()
    private val random = SecureRandom()
    private var latest = Submission()
    @Volatile private var running = false
    @Volatile private var closing = false
    private var route: Route? = null
    private var health: LinkHealth? = null
    private var stats = LinkMetrics()
    private var sentCount = 0L
    private var measuredHz = 0f
    private var needsThrottleRelease = true
    @Volatile private var releaseAcknowledged = false
    private var releaseRequest = 0
    @Volatile var epoch = 0
        private set
    private var senderThread: Thread? = null
    private var supervisorThread: Thread? = null
    private fun now() = SystemClock.elapsedRealtime()
    private fun live(gen: Int) = running && generation.get() == gen
    @Synchronized fun diagnostics(): String = stats.describe(now(), health)

    @Synchronized private fun acceptTelemetry(gen: Int, source: Channel, t: Protocol.Telemetry) {
        if (!live(gen) || source != route?.channel) return
        val h = health ?: return
        val time = now()
        val previous = h.phase
        if (!h.accept(t, time)) { stats.rejected++; return }
        if (h.advanced) stats.rtt.add(h.rtt)
        if (previous != LinkHealth.Phase.ACTIVE) {
            // 握手或暂停期间的触摸不得成为恢复后的第一条指令。
            clearInputs()
            stats.confirmed(time)
            if (route?.activeSince == -1L) route?.activeSince = time
            Log.i(TAG, "连接已确认，通道 $source，首包往返 ${h.rtt} 毫秒")
            LockSupport.unpark(senderThread)
            LockSupport.unpark(supervisorThread)
        }
        if (closing && t.ackRequestId == releaseRequest) releaseAcknowledged = true
        feedback = Feedback(t, time, epoch)
    }

    @Synchronized fun start() {
        if (running && !closing) return
        stopImmediately()
        val gen = generation.incrementAndGet()
        running = true
        closing = false
        stats = LinkMetrics()
        sentCount = 0
        measuredHz = 0f
        senderThread = thread(name = "link-sender", isDaemon = true) { senderLoop(gen) }
        supervisorThread = thread(name = "link-supervisor", isDaemon = true) { supervisorLoop(gen) }
    }

    @Synchronized private fun stopImmediately() {
        running = false
        generation.incrementAndGet()
        val previous = route
        route = null
        health = null
        clearInputs()
        LockSupport.unpark(senderThread)
        LockSupport.unpark(supervisorThread)
        if (previous != null) thread(name = "link-close", isDaemon = true) { previous.close() }
    }

    /** 先通知电脑释放，界面线程不等待。到达上限后仍有电脑端看门狗。 */
    @Synchronized fun stop() {
        if (!running || closing) return
        releaseAcknowledged = false
        releaseRequest = request.incrementAndGet()
        closing = true
        val gen = generation.get()
        LockSupport.unpark(senderThread)
        thread(name = "link-release", isDaemon = true) {
            val deadline = now() + 180
            while (live(gen) && !releaseAcknowledged && now() < deadline) Thread.sleep(5)
            synchronized(this) { if (live(gen)) stopImmediately() }
        }
    }

    @Synchronized fun reconnect() { stopImmediately(); start() }
    @Synchronized fun submit(output: ControlOutput, calibrated: Boolean, throttleEngaged: Boolean,
        controls: AuxControls, aircraft: Int, yoke: Boolean, controlAt: Long, expectedEpoch: Int) {
        if (expectedEpoch != epoch) return
        if (!throttleEngaged) needsThrottleRelease = false
        val old = latest
        val changed = old.controls != controls || old.throttleEngaged != throttleEngaged ||
            old.yoke != yoke || old.aircraft != aircraft || old.calibrated != calibrated
        // 体感轴与时间戳只由采样线程成对替换。UI 不能用旧角度覆盖新样本。
        latest = Submission(old.output.copy(rudder = output.rudder, throttle = output.throttle),
            calibrated, throttleEngaged && !needsThrottleRelease, controls, aircraft,
            yoke, old.sampleAt, controlAt, if (changed) request.incrementAndGet() else old.request)
        if (changed || old.output.rudder != output.rudder || old.output.throttle != output.throttle)
            LockSupport.unpark(senderThread)
    }
    /** 独立传感器线程仅替换姿态，不能替界面保活油门或触控。 */
    @Synchronized fun submitAttitude(output: ControlOutput, sampleAt: Long) {
        if (sampleAt < latest.sampleAt) return
        val resume = sampleAt - latest.sampleAt > Protocol.SAMPLE_LIMIT_MS
        latest = latest.copy(output = latest.output.copy(aileron = output.aileron, elevator = output.elevator), sampleAt = sampleAt)
        if (resume || latest.yoke && health?.phase == LinkHealth.Phase.ACTIVE)
            LockSupport.unpark(senderThread)
    }

    private fun clearInputs() {
        feedback = null
        needsThrottleRelease = true
        latest = Submission(aircraft = latest.aircraft)
        epoch++
    }

    private fun beginSession(time: Long) {
        val old = health?.session
        var id: Int
        do { id = random.nextInt() } while (id == 0 || id == old)
        health = LinkHealth(id, time)
        clearInputs()
        LockSupport.unpark(senderThread)
    }

    @Synchronized private fun attach(gen: Int, candidate: Route): Boolean {
        if (!live(gen) || closing || route != null) return false
        route = candidate
        beginSession(now())
        return true
    }

    /** 返回需要从外部关闭的旧通道。持锁期间不做网络读写或等待。 */
    @Synchronized private fun checkHealth(gen: Int, retry: RetrySchedule): Route? {
        if (!live(gen) || closing) return null
        val active = route ?: return null
        val h = health ?: return null
        val time = now()
        if (active.activeSince >= 0 && time - active.activeSince >= 3000 && h.phase == LinkHealth.Phase.ACTIVE)
            retry.healthy()
        val connected = !active.sendFailed && active.connected()
        when (h.action(time, connected, active.writingSince)) {
            LinkHealth.Action.KEEP -> return null
            LinkHealth.Action.RELEASE -> {
                val why = if (time - h.lastTelemetry < 150) "电脑确认停滞" else "遥测中断"
                stats.interrupted(time, why, false)
                stats.pauses++
                clearInputs()
                Log.i(TAG, "$why，暂停输出并保留通道")
                LockSupport.unpark(senderThread)
            }
            LinkHealth.Action.RENEW -> {
                stats.renewals++
                Log.i(TAG, "原通道重新握手")
                beginSession(time)
            }
            LinkHealth.Action.REOPEN -> {
                val why = when {
                    active.sendFailed -> "发送失败"
                    !connected -> "通道关闭"
                    active.writingSince >= 0 && time - active.writingSince >= 650 -> "写入阻塞"
                    else -> "握手超时"
                }
                stats.interrupted(time, why, true)
                Log.i(TAG, "${active.channel} $why，重新连接")
                route = null
                health = null
                clearInputs()
                retry.failed(time)
                return active
            }
        }
        return null
    }

    @Synchronized private fun report(gen: Int, searching: String) {
        if (!live(gen)) return
        val current = route
        val h = health
        val message = when (h?.phase) {
            LinkHealth.Phase.ACTIVE -> current?.name
            LinkHealth.Phase.HOLD -> "通信停顿 · 暂停操纵"
            LinkHealth.Phase.PROBING -> "正在确认${current?.name}连接"
            null -> searching
        }
        onStatus(Status(current?.channel ?: Channel.NONE, h?.phase == LinkHealth.Phase.ACTIVE,
            message, measuredHz, sentCount, h?.rtt ?: -1, epoch))
    }

    private fun supervisorLoop(gen: Int) {
        val retry = RetrySchedule()
        var searching = "正在查找电脑"
        var nextAttempt = 0L
        while (live(gen)) {
            try {
                val removed = checkHealth(gen, retry)
                if (removed != null) {
                    removed.close()
                    nextAttempt = retry.next
                    searching = "连接中断 · 正在恢复"
                }
                report(gen, searching)
                if (live(gen) && !closing && synchronized(this) { route == null } && now() >= nextAttempt) {
                    val address = bluetoothAddress()
                    if (!address.isNullOrBlank() && now() >= retry.next) {
                        val radio = BluetoothLink(appContext) { acceptTelemetry(gen, Channel.BLUETOOTH, it) }
                        report(gen, "正在连接蓝牙电脑")
                        if (radio.connect(address)) {
                            val candidate = Route(Channel.BLUETOOTH, "蓝牙", { radio.ready }, radio::send, radio::close)
                            if (!attach(gen, candidate)) radio.close()
                            continue
                        }
                        radio.close()
                        searching = radio.message
                        retry.failed(now())
                    } else if (address.isNullOrBlank()) searching = "等待 USB 网络共享或 ADB"
                    if (!live(gen) || closing) continue
                    report(gen, searching)
                    val wired = findWired(gen)
                    if (wired != null) {
                        if (!attach(gen, wired)) wired.close()
                    } else {
                        // 蓝牙不可用时仍尝试有线回退，重试不强行抢占任何正在工作的通道。
                        val after = now()
                        nextAttempt = if (address.isNullOrBlank()) after + 550 else
                            retry.next.coerceIn(after + 60, after + 650)
                    }
                }
                LockSupport.parkNanos(20_000_000)
            } catch (e: Exception) {
                Log.e(TAG, "连接检查异常，释放后重试", e)
                val old = synchronized(this) {
                    if (!live(gen)) return
                    stats.interrupted(now(), "连接检查异常", true)
                    val previous = route
                    route = null
                    health = null
                    clearInputs()
                    previous
                }
                old?.close()
                retry.failed(now())
                nextAttempt = retry.next
                searching = "正在重试连接"
            }
        }
    }

    private fun findWired(gen: Int): Route? {
        val udp = UdpLink({}, { acceptTelemetry(gen, Channel.USB_TETHER_UDP, it) })
        var keepUdp = false
        try {
            udp.start()
            // 先给 USB 发现包回程时间。无需固定等满一秒才尝试本机转发。
            val deadline = now() + 180
            while (live(gen) && !closing && !udp.isReady && now() < deadline)
                LockSupport.parkNanos(10_000_000)
            if (!live(gen) || closing) return null
            if (udp.isReady) {
                keepUdp = true
                return Route(Channel.USB_TETHER_UDP, "USB 网络共享", { udp.isReady },
                    { udp.send(it, it.size) }, udp::stop)
            }
            val tcp = TcpLink { acceptTelemetry(gen, Channel.ADB_REVERSE_TCP, it) }
            return if (tcp.connect(350)) Route(Channel.ADB_REVERSE_TCP, "ADB", { tcp.isReady },
                { tcp.send(it, it.size) }, tcp::close) else null
        } finally {
            if (!keepUdp) udp.stop()
        }
    }

    private fun buildState(h: LinkHealth, seq: Int, time: Long): Protocol.State {
        val snapshot = latest
        val controlAge = (time - snapshot.updatedAt).coerceIn(0, 65535).toInt()
        val sampleAge = (time - snapshot.sampleAt).coerceIn(0, 65535).toInt()
        val release = closing || snapshot.updatedAt == 0L || controlAge > Protocol.CONTROL_LIMIT_MS ||
            h.phase == LinkHealth.Phase.HOLD
        val probe = h.phase == LinkHealth.Phase.PROBING
        var flags = Protocol.aircraftFlags(snapshot.aircraft)
        if (snapshot.calibrated) flags = flags or Protocol.FLAG_CALIBRATED
        if (probe) flags = flags or Protocol.FLAG_LINK_PROBE
        else if (release) flags = flags or Protocol.FLAG_RELEASE
        else {
            if (snapshot.yoke && sampleAge <= Protocol.SAMPLE_LIMIT_MS) flags = flags or Protocol.FLAG_YOKE_ENABLED
            if (snapshot.throttleEngaged && !needsThrottleRelease) flags = flags or Protocol.FLAG_THROTTLE_ENGAGED
        }
        val neutral = probe || release
        return Protocol.State(seq, flags,
            if (neutral || flags and Protocol.FLAG_YOKE_ENABLED == 0) 0 else Protocol.axisToWire(snapshot.output.elevator),
            if (neutral || flags and Protocol.FLAG_YOKE_ENABLED == 0) 0 else Protocol.axisToWire(snapshot.output.aileron),
            if (neutral) 0 else Protocol.axisToWire(snapshot.output.rudder),
            if (neutral || flags and Protocol.FLAG_THROTTLE_ENGAGED == 0) 0 else Protocol.axisToWire(snapshot.output.throttle),
            if (neutral) 0 else snapshot.controls.buttons, if (neutral) 0 else snapshot.controls.aux,
            time.toInt(), h.session, sampleAge, controlAge,
            if (closing) releaseRequest else snapshot.request,
            if (neutral) 0 else Protocol.axisToWire(snapshot.controls.steering),
            if (neutral) 0 else snapshot.controls.command, if (neutral) 0 else snapshot.controls.steeringMode,
            if (neutral) 0 else snapshot.controls.commandId)
    }

    private fun senderLoop(gen: Int) {
        val packet = ByteArray(Protocol.STATE_SIZE)
        var seq = 0
        var policy = SendPolicy()
        var previous: LinkHealth? = null
        var rateAt = now()
        var rateCount = 0
        while (live(gen)) {
            var sleepMs = 100L
            var target: Route? = null
            var frame: Protocol.State? = null
            val time = now()
            synchronized(this) {
                if (!live(gen)) return
                if (time - rateAt >= 1000) {
                    measuredHz = rateCount * 1000f / (time - rateAt)
                    rateAt = time
                    rateCount = 0
                }
                val active = route
                val h = health
                if (active != null && !active.sendFailed && h != null) {
                    if (previous !== h) { previous = h; policy = SendPolicy() }
                    val state = buildState(h, seq, time)
                    val step = if (active.channel == Channel.BLUETOOTH) h.interval(seq, time) else 10
                    sleepMs = policy.waitMs(state, time, step)
                    if (sleepMs == 0L) {
                        Protocol.encodeState(state, packet)
                        active.writingSince = time
                        h.sending(state, time, policy.idle(state))
                        target = active
                        frame = state
                    }
                }
            }
            val output = target
            if (output == null) {
                LockSupport.parkNanos(sleepMs * 1_000_000)
                continue
            }
            val state = checkNotNull(frame)
            // 写入不能持有管理器锁。旧写入即使延后返回，也无法改写新通道的状态。
            val sent = try { output.write(packet) } catch (e: Exception) {
                Log.e(TAG, "通道发送异常，准备恢复", e)
                false
            }
            synchronized(this) {
                if (!live(gen)) return
                output.writingSince = -1
                if (route === output) {
                    if (!sent) {
                        output.sendFailed = true
                        LockSupport.unpark(supervisorThread)
                    } else if (health === previous) {
                        policy.sent(state, time)
                        stats.sent(state, time)
                        if (state.flags and Protocol.FLAG_RELEASE != 0 && !closing &&
                            state.controlAgeMs > Protocol.CONTROL_LIMIT_MS && latest.updatedAt > 0) stats.stale++
                        seq++
                        sentCount++
                        rateCount++
                    }
                }
            }
        }
    }

    private companion object { const val TAG = "LinkManager" }
}
