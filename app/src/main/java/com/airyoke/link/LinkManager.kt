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
        var faultSince = -1L
        var retryPaired = false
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
    private var dual: DualSession? = null
    private var reserve: Route? = null
    private var reserveSince = 0L
    private var reserveThread: Thread? = null
    private var sequence = 0
    private var lastFrame: Protocol.State? = null
    private var changes = 0
    private val incidents = IncidentRecorder(runCatching {
        appContext.getExternalFilesDir(null)?.resolve("Incidents")
    }.getOrNull())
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
    @Synchronized fun diagnostics(): String {
        val d = dual
        val r = reserve
        val t = now()
        val detail = if (d?.enrolled != true) "单通道" else {
            val status = when {
                d.claiming -> "交接确认中"
                r == null -> "正在查找备用通道"
                d.standby.ready(t) -> "备用 ${r.name} 就绪"
                else -> "正在验证 ${r.name}"
            }
            "$status　主备切换 $changes 次\n主路往返 / 波动　${d.activeQuality.smoothed} / ${d.activeQuality.jitter} 毫秒"
        }
        return "$detail\n" + stats.describe(t, health)
    }
    @Synchronized fun throttleStopped(reason: String) {
        incidents.trigger(now(), "油门保护 · $reason")
        stats.throttleStops++
        stats.lastThrottleStop = reason
        Log.i(TAG, "油门保护 · $reason")
    }

    @Synchronized private fun acceptTelemetry(gen: Int, source: Channel, t: Protocol.Telemetry) {
        if (!live(gen)) return
        val h = health ?: return
        val time = now()
        val d = dual
        val primary = source == route?.channel
        val proof = t.proof
        if (d != null) {
            if (proof == null || proof.route != Continuity.route(source) ||
                proof.generation != d.generation || proof.echo != t.ackSeq ||
                t.ackSession != h.session || !d.seal.verify(t)) { stats.rejected++; return }
            if (!primary) {
                if (source == reserve?.channel && (proof.kind == Continuity.BEAT || proof.kind == Continuity.WARMING))
                    d.standby.accept(t, time)
                return
            }
            if (proof.kind != Continuity.CONTROL) return
        } else {
            if (!primary || proof != null) return
            if (source == Channel.BLUETOOTH && t.ackRequestId == Continuity.SUPPORT && h.matchesProbe(t, time)) {
                dual = DualSession(ByteArray(LinkProof.TAG_SIZE).also(random::nextBytes))
                LockSupport.unpark(senderThread)
                return
            }
        }
        val previous = h.phase
        if (!h.accept(t, time)) { stats.rejected++; return }
        if (h.advanced) {
            stats.rtt.add(h.rtt)
            if (d?.claiming == true) {
                changes++
                incidents.trigger(time, "主备交接已确认 · ${route?.name}")
            }
            d?.confirmed(t)
            d?.activeQuality?.measure(h.rtt)
        }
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
        feedback = Feedback(if (proof == null) t else t.copy(proof = null), time, epoch)
    }

    @Synchronized fun start() {
        if (running && !closing) return
        stopImmediately()
        val gen = generation.incrementAndGet()
        running = true
        closing = false
        stats = LinkMetrics()
        sentCount = 0
        sequence = 0
        changes = 0
        measuredHz = 0f
        startSender(gen)
        supervisorThread = thread(name = "link-supervisor", isDaemon = true) { supervisorLoop(gen) }
    }

    @Synchronized private fun stopImmediately() {
        running = false
        generation.incrementAndGet()
        val previous = route
        endDual()
        incidents.close()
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

    private fun endDual() {
        dual = null
        lastFrame = null
        val old = reserve
        reserve = null
        LockSupport.unpark(reserveThread)
        if (old != null) thread(name = "standby-close", isDaemon = true) { old.close() }
    }

    private fun beginSession(time: Long) {
        endDual()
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
        maintainReserve(gen, active, time)
        val connected = !active.sendFailed && active.connected()
        if (tryTransfer(gen, active, h, time, connected)) return null
        // 主连接关闭恰好碰上备用心跳写入时，给在途回包一次完成机会。
        // 不重发旧值，不延长任何帧的 200 ms 有效期，桥接独立负责过期释放。
        val d = dual
        if (!connected && d != null && !d.claiming && reserve != null &&
            h.phase == LinkHealth.Phase.ACTIVE && d.standby.lastReply >= 0) {
            if (active.faultSince < 0) active.faultSince = time
            if (time - active.faultSince < 60 && time - h.lastProgress < 145 &&
                time - d.standby.lastReply <= 150 && time - latest.updatedAt in 0..120L) return null
            Log.i(TAG, "备用通道未满足交接条件，连续确认 ${d.standby.consecutive}，" +
                "回包间隔 ${time - d.standby.lastReply} ms，控制年龄 ${time - latest.updatedAt} ms")
        }
        val action = h.action(time, connected, active.writingSince)
        // 已经触发保护的会话须重新协商密钥，不能只在有线通道上恢复为未认证的热备。
        active.retryPaired = d != null && active.channel != Channel.BLUETOOTH
        val reconnect = action == LinkHealth.Action.RENEW && active.retryPaired
        when (if (reconnect) LinkHealth.Action.REOPEN else action) {
            LinkHealth.Action.KEEP -> return null
            LinkHealth.Action.RELEASE -> {
                val why = if (time - h.lastTelemetry < 150) "电脑确认停滞" else "遥测中断"
                incidents.trigger(time, why)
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
                    reconnect -> "双链路会话重新协商"
                    active.sendFailed -> "发送失败"
                    !connected -> "通道关闭"
                    active.writingSince >= 0 && time - active.writingSince >= 650 -> "写入阻塞"
                    else -> "握手超时"
                }
                incidents.trigger(time, why)
                stats.interrupted(time, why, true)
                Log.i(TAG, "${active.channel} $why，重新连接")
                endDual()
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
        incidents.sample(now(), current?.channel?.name ?: "NONE", lastFrame,
            feedback?.packet, h?.rtt ?: -1, h?.pending() ?: -1)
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
        var retryAdbFirst = false
        while (live(gen)) {
            try {
                val removed = checkHealth(gen, retry)
                if (removed != null) {
                    // 只给已工作过的 ADB 一次优先恢复机会，失败后仍按原顺序回退。
                    retryAdbFirst = !removed.retryPaired &&
                        removed.channel == Channel.ADB_REVERSE_TCP && removed.activeSince >= 0
                    removed.close()
                    nextAttempt = retry.next
                    searching = "连接中断 · 正在恢复"
                }
                report(gen, searching)
                if (live(gen) && !closing && synchronized(this) { route == null } && now() >= nextAttempt) {
                    if (retryAdbFirst) {
                        retryAdbFirst = false
                        val adb = findAdb(gen)
                        if (adb != null) {
                            if (!attach(gen, adb)) adb.close()
                            continue
                        }
                    }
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
                    endDual()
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

    // 与主路调度完全分开。扫描、拨号和写入只在后台线程进行。
    private fun maintainReserve(gen: Int, owner: Route, time: Long) {
        val d = dual ?: return
        if (!d.enrolled) return
        if (d.claiming && time - d.switchedAt >= 170) {
            // 不知道桥接是否已经交接时禁止盲目退回旧代次。
            owner.sendFailed = true
        }
        val other = reserve
        if (other != null && (other.sendFailed || !other.connected() ||
                other.writingSince >= 0 && time - other.writingSince > 300 ||
                time - maxOf(reserveSince, d.standby.lastReply) > 1500)) {
            reserve = null
            if (d.standby.lastReply >= 0) incidents.trigger(time, "备用通道失效 · ${other.name}")
            d.standby = StandbyHealth()
            thread(name = "standby-close", isDaemon = true) { other.close() }
        }
        if (reserveThread?.isAlive != true) {
            reserveThread = thread(name = "link-standby", isDaemon = true) { reserveLoop(gen, d) }
        }
    }

    private fun openReserve(gen: Int, owner: Channel, preferAdb: Boolean): Route? {
        if (owner == Channel.BLUETOOTH) return if (preferAdb) findAdb(gen) ?: findWired(gen) else findWired(gen)
        val address = bluetoothAddress()?.takeIf { it.isNotBlank() } ?: return null
        val radio = BluetoothLink(appContext) { acceptTelemetry(gen, Channel.BLUETOOTH, it) }
        return if (radio.connect(address)) Route(Channel.BLUETOOTH, "蓝牙", { radio.ready },
            radio::send, radio::close) else null
    }

    private fun reserveLoop(gen: Int, d: DualSession) {
        val buffer = ByteArray(Protocol.MAX_STATE_SIZE)
        val retry = RetrySchedule()
        var preferAdb = true
        while (live(gen) && !closing) {
            var search: Route? = null
            var target: Route? = null
            val time = now()
            synchronized(this) {
                if (!live(gen) || closing || dual !== d) return
                val other = reserve
                if (other == null) {
                    if (time >= retry.next) search = route
                } else if (other.writingSince < 0 && !other.sendFailed && !d.claiming) {
                    val h = health ?: return
                    val beat = Protocol.State(sequence++, Protocol.FLAG_LINK_PROBE or
                        Protocol.aircraftFlags(latest.aircraft), 0, 0, 0, 0, 0, 0, time.toInt(), h.session)
                    val signed = d.seal.sign(beat, Continuity.BEAT,
                        Continuity.route(other.channel), d.generation, d.standby.echo)
                    Protocol.encodeState(signed, buffer)
                    d.standby.sending(beat.seq, time)
                    other.writingSince = time
                    target = other
                }
            }
            val owner = search
            if (owner != null) {
                val candidate = try { openReserve(gen, owner.channel, preferAdb) } catch (_: Exception) { null }
                if (owner.channel == Channel.BLUETOOTH) preferAdb = !preferAdb
                if (candidate == null) retry.failed(now()) else {
                    val stored = synchronized(this) {
                        if (!live(gen) || closing || dual !== d || owner !== route || reserve != null) false
                        else {
                            reserve = candidate
                            reserveSince = now()
                            d.standby = StandbyHealth()
                            true
                        }
                    }
                    if (!stored) candidate.close() else retry.healthy()
                }
            }
            val output = target
            if (output != null) {
                val sent = try { output.write(buffer) } catch (_: Exception) { false }
                synchronized(this) {
                    output.writingSince = -1
                    if (!sent && reserve === output) {
                        output.sendFailed = true
                        retry.failed(now())
                    }
                }
            }
            LockSupport.parkNanos(50_000_000)
        }
    }

    private fun tryTransfer(gen: Int, active: Route, h: LinkHealth, time: Long, connected: Boolean): Boolean {
        val d = dual ?: return false
        val other = reserve ?: return false
        val quality = d.standby
        if (closing || d.claiming || !d.enrolled || h.phase != LinkHealth.Phase.ACTIVE ||
            !quality.ready(time) || other.writingSince >= 0 || !other.connected() || other.sendFailed ||
            time - latest.updatedAt !in 0..120L || time - h.lastProgress > 180) return false
        val backup = quality.latest ?: return false
        val previous = lastFrame ?: return false
        if (previous.flags and (Protocol.FLAG_LINK_PROBE or Protocol.FLAG_RELEASE) != 0 ||
            backup.systemFlags and 1 == 0 || backup.aircraft != latest.aircraft ||
            backup.engineFlags and Protocol.ENGINE_MODEL_MISMATCH != 0 ||
            previous.aircraft != latest.aircraft) return false
        if (latest.throttleEngaged && (backup.systemFlags and Protocol.SYSTEM_THROTTLE_REARM != 0 ||
                latest.aircraft != 3 && (backup.engineFlags and 5 != 5 ||
                backup.engineAgeMs + time - quality.lastReply >= 500))) return false

        val fault = !connected || h.stalled(time) ||
            active.writingSince >= 0 && time - active.writingSince >= 90
        if (!fault) {
            // 计划切换只在操纵空闲时发生。关键阶段只允许故障接替。
            val initial = d.generation == 0 && active.channel == Channel.BLUETOOTH
            val stationary = backup.ground == 2 && backup.airspeedKt in 0f..3f &&
                kotlin.math.abs(latest.output.aileron) < .05f && kotlin.math.abs(latest.output.elevator) < .05f
            if (!quality.stable(time) || !initial && (time - d.switchedAt < Continuity.COOLDOWN_MS ||
                    !quality.quality.betterThan(d.activeQuality)) ||
                !initial && active.channel != Channel.BLUETOOTH && d.activeQuality.slow < 3 ||
                latest.yoke && !stationary || latest.throttleEngaged || latest.controls.buttons != 0 ||
                latest.controls.command != 0 || latest.output.rudder != 0f || latest.controls.steering != 0f) return false
        }
        // 不改变逻辑 epoch；仍需收到新通道的签名回执。超时由原有保护路径交还。
        d.switch(time)
        route = other
        other.activeSince = time
        reserve = active
        reserveSince = time
        if (fault) incidents.trigger(time, "主链路异常 · ${active.name}")
        Log.i(TAG, "申请操纵权交接 ${active.name} → ${other.name}")
        startSender(gen)
        LockSupport.unpark(reserveThread)
        return true
    }

    private fun findAdb(gen: Int): Route? {
        val tcp = TcpLink { acceptTelemetry(gen, Channel.ADB_REVERSE_TCP, it) }
        return if (tcp.connect(350)) Route(Channel.ADB_REVERSE_TCP, "ADB", { tcp.isReady },
            { tcp.send(it, it.size) }, tcp::close) else null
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
            return findAdb(gen)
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

    // 旧的系统写入可能还在阻塞，新通道必须拥有独立发送线程和缓冲区。
    private fun startSender(gen: Int) {
        val old = senderThread
        senderThread = thread(start = false, name = "link-sender", isDaemon = true) { senderLoop(gen) }
        senderThread!!.start()
        LockSupport.unpark(old)
    }

    private fun senderLoop(gen: Int) {
        val legacy = ByteArray(Protocol.STATE_SIZE)
        val paired = ByteArray(Protocol.MAX_STATE_SIZE)
        var packet = legacy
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
                if (!live(gen) || Thread.currentThread() !== senderThread) return
                if (time - rateAt >= 1000) {
                    measuredHz = rateCount * 1000f / (time - rateAt)
                    rateAt = time
                    rateCount = 0
                }
                val active = route
                val h = health
                if (active != null && !active.sendFailed && h != null) {
                    if (previous !== h) { previous = h; policy = SendPolicy() }
                    val d = dual
                    val state = buildState(h, sequence, time)
                    val step = when (active.channel) {
                        Channel.BLUETOOTH -> h.interval(time)
                        Channel.ADB_REVERSE_TCP -> h.adbInterval(time)
                        else -> 10
                    }
                    sleepMs = policy.waitMs(state, time, step, if (d?.claiming == true) 25 else if (d != null) 90 else 200)
                    if (sleepMs == 0L) {
                        if (active.channel == Channel.ADB_REVERSE_TCP && step > 10) stats.adbBackoffFrames++
                        val encoded = when {
                            d != null -> d.protect(state, active.channel)
                            active.channel == Channel.BLUETOOTH && h.phase == LinkHealth.Phase.PROBING ->
                                state.copy(requestId = Continuity.OFFER)
                            else -> state
                        }
                        packet = if (encoded.proof == null) legacy else paired
                        Protocol.encodeState(encoded, packet)
                        active.writingSince = time
                        h.sending(state, time, policy.idle(state))
                        sequence++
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
                if (Thread.currentThread() !== senderThread) return
                if (route === output) {
                    if (!sent) {
                        output.sendFailed = true
                        LockSupport.unpark(supervisorThread)
                    } else if (health === previous) {
                        policy.sent(state, time)
                        stats.sent(state, time)
                        if (state.flags and Protocol.FLAG_RELEASE != 0 && !closing &&
                            state.controlAgeMs > Protocol.CONTROL_LIMIT_MS && latest.updatedAt > 0 &&
                            health?.phase == LinkHealth.Phase.ACTIVE) {
                            stats.stale++
                            if (lastFrame?.let { it.flags and Protocol.FLAG_RELEASE == 0 } == true)
                                incidents.trigger(time, "手机控制更新超过 200 毫秒")
                        }
                        lastFrame = state
                        sentCount++
                        rateCount++
                    }
                }
            }
        }
    }

    private companion object { const val TAG = "LinkManager" }
}
