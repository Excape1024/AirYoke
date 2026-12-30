package com.airyoke.link

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 诊断取样只留不可变快照。连接管理器在断线期间也应继续传入单调时钟。
 * 每次事件最多复制一次窗口，排队、写入失败均可丢弃报告，不能拖住操纵。
 */
internal class IncidentRecorder(private val directory: File?) {
    private class Sample(
        val at: Long, val channel: String, state: Protocol.State?,
        telemetry: Protocol.Telemetry?, val observedMs: Long, val rtt: Int, val pending: Int,
    ) {
        // 只取诊断所需的数值。环形缓存和落盘队列都不持有会话、认证字段或原始数据包。
        val sent = state != null
        val seq = state?.seq ?: 0
        val timestamp = state?.timestampMs ?: 0
        val aircraft = state?.aircraft ?: 0
        val flags = state?.flags ?: 0
        val buttons = state?.buttons ?: 0
        val sampleAge = state?.sampleAgeMs ?: 0
        val controlAge = state?.controlAgeMs ?: 0
        val elevator = state?.elevator ?: 0
        val aileron = state?.aileron ?: 0
        val rudder = state?.rudder ?: 0
        val throttle = state?.throttle ?: 0
        val received = telemetry != null
        val ack = telemetry?.takeIf { it.ackSession != 0 }?.ackSeq
        val down = telemetry?.seq ?: 0
        val systemFlags = telemetry?.systemFlags ?: 0
        val engineFlags = telemetry?.engineFlags ?: 0
        val engineAge = telemetry?.engineAgeMs ?: 65535
        val left = telemetry?.throttlePos ?: Float.NaN
        val right = telemetry?.throttlePos2 ?: Float.NaN
        val n1Left = telemetry?.n1Left ?: Float.NaN
        val n1Right = telemetry?.n1Right ?: Float.NaN
        val speed = telemetry?.airspeedKt ?: Float.NaN
        val altitude = telemetry?.altitudeFt ?: Float.NaN
        val verticalSpeed = telemetry?.verticalSpeedFpm ?: Float.NaN
    }
    private class Incident(val at: Long, val utc: Long) {
        val events = mutableListOf<Pair<Long, String>>()
        var omitted = 0
    }

    private val samples = ArrayDeque<Sample>(CAPACITY)
    private var observedAt = 0L
    private var recording: Incident? = null
    private val queued = AtomicInteger()
    private val failures = AtomicInteger()
    internal val pendingWrites get() = queued.get()
    internal val droppedReports get() = failures.get()

    @Synchronized fun sample(now: Long, channel: String, state: Protocol.State?,
                             telemetry: Protocol.Telemetry?, rttMs: Int = -1, pending: Int = -1) {
        if (directory == null) return
        // 手机挂起后可能跳过整个后半窗口。必须先封存，再允许新样本挤出旧数据。
        val deadline = recording?.let { it.at + AFTER }
        if (deadline != null && now > deadline) finish(false)
        val last = samples.peekLast()
        if (last == null || now - last.at >= STEP) {
            if (last == null || !last.received || telemetry == null ||
                last.down != telemetry.seq || last.ack != telemetry.ackSeq) observedAt = now
            if (samples.size == CAPACITY) samples.removeFirst()
            val label = when (channel) {
                "ADB", "ADB 有线", "ADB_REVERSE_TCP" -> "ADB"
                "蓝牙", "BLUETOOTH" -> "BLUETOOTH"
                "USB 网络共享", "USB_TETHER_UDP" -> "USB_TETHER_UDP"
                "无", "无连接", "NONE" -> "NONE"
                else -> "未知"
            }
            samples.addLast(Sample(now, label, state, telemetry, now - observedAt, rttMs, pending))
        }
        if (deadline == now) finish(false)
    }

    /** 仅接受内部固定原因，不传入原始设备地址、会话号、异常或用户输入。 */
    @Synchronized fun trigger(now: Long, reason: String) {
        if (directory == null) return
        val at = maxOf(now, samples.peekLast()?.at ?: now, recording?.at ?: now)
        recording?.let { if (at - it.at > AFTER) finish(false) }
        val incident = recording ?: Incident(at, System.currentTimeMillis()).also { recording = it }
        if (incident.events.size < 64) incident.events.add(at - incident.at to reason.take(80))
        else incident.omitted++
    }

    /** 退出前交给后台写入，不等待磁盘。再次启动时从空窗口开始。 */
    @Synchronized fun close() {
        finish(true)
        samples.clear()
    }

    private fun finish(interrupted: Boolean) {
        val incident = recording ?: return
        recording = null
        val rows = samples.toTypedArray()
        queued.incrementAndGet()
        try {
            writer.execute {
                try {
                    save(incident, rows.filter { it.at - incident.at in -BEFORE..AFTER }, interrupted)
                } catch (_: Exception) {
                    failures.incrementAndGet()
                } finally {
                    queued.decrementAndGet()
                }
            }
        } catch (_: RuntimeException) {
            failures.incrementAndGet()
            queued.decrementAndGet()
        }
    }

    private fun save(incident: Incident, rows: List<Sample>, interrupted: Boolean) {
        val folder = directory ?: return
        if (!folder.isDirectory && !folder.mkdirs()) throw java.io.IOException()
        val instant = Instant.ofEpochMilli(incident.utc)
        val name = "AirYoke-Phone-${stamp.format(instant)}-${UUID.randomUUID().toString().take(8)}"
        val csv = File(folder, "$name.csv")
        val text = File(folder, "$name.txt")
        val csvPart = File(folder, "$name.csv.part")
        val textPart = File(folder, "$name.txt.part")
        try {
            Files.newBufferedWriter(csvPart.toPath(), CREATE_NEW).use { out ->
                out.appendLine("relative_ms,channel,seq,timestamp_ms,ack_seq,aircraft,flags,system_flags,engine_flags," +
                    "input_age_ms,control_age_at_send_ms,sample_age_at_send_ms,rtt_ms,pending," +
                    "elevator_pct,aileron_pct,rudder_pct,throttle_target_pct,brake,lever_left_pct,lever_right_pct," +
                    "n1_left_pct,n1_right_pct,airspeed_kt,altitude_ft,vertical_speed_fpm,throttle_writing,rearm," +
                    "telemetry_seq,observed_ms,engine_age_ms")
                for (row in rows) out.appendLine(row.csv(incident.at))
            }
            Files.newBufferedWriter(textPart.toPath(), CREATE_NEW).use { out ->
                out.appendLine("AirYoke 手机端通信事件")
                out.appendLine("首次触发时间  $instant (UTC)")
                out.appendLine("采样数  ${rows.size}，最多 50 Hz" + if (interrupted) "，退出时提前保存" else "")
                if (rows.isNotEmpty()) {
                    out.appendLine("采样范围  ${rows.first().at - incident.at} 至 ${rows.last().at - incident.at} 毫秒")
                    out.appendLine("观察到的通道  " + rows.map { it.channel }.distinct().joinToString("、"))
                    val rtt = rows.map { it.rtt }.filter { it >= 0 }.sorted()
                    if (rtt.isNotEmpty()) out.appendLine("采样往返 P95  ${rtt[(rtt.size * 95 - 1) / 100]} 毫秒")
                    rows.mapNotNull { sample -> sample.controlAge.takeIf { sample.sent } }.maxOrNull()?.let { out.appendLine("最大控制年龄  $it 毫秒") }
                }
                out.appendLine("事件记录（相对首次触发）")
                for ((ms, reason) in incident.events) {
                    val safe = reason.filterNot { it.isISOControl() }
                    out.appendLine("$ms 毫秒  " + if (privateText.containsMatchIn(safe)) "已隐藏" else safe)
                }
                if (incident.omitted > 0) out.appendLine("另有 ${incident.omitted} 次触发未逐条记录")
                out.appendLine("CSV 中的轴值以百分比表示，空白表示不可用或未启用。input_age_ms 为发送后经过的时间，observed_ms 为首次采到同一遥测后经过的时间。")
                out.appendLine("两端时钟可能有偏差。请结合 seq、timestamp_ms 和 ack_seq 对照，不据本表单独判定故障原因。")
            }
            Files.move(csvPart.toPath(), csv.toPath())
            try {
                Files.move(textPart.toPath(), text.toPath())
            } catch (e: Exception) {
                csv.delete()
                throw e
            }
        } finally {
            csvPart.delete()
            textPart.delete()
        }
        // 只清理本组件命名的报告，成对保留。共用同一个写线程，清理不会与下一份写入交错。
        val groups = folder.listFiles()?.filter { owned.matches(it.name) && it.isFile && !Files.isSymbolicLink(it.toPath()) }
            ?.groupBy { it.name.substringBeforeLast('.') } ?: return
        var size = 0L
        var kept = 0
        for (group in groups.values.sortedByDescending { files -> files.maxOf { it.lastModified() } }) {
            val bytes = group.sumOf { it.length() }
            if (group.size == 2 && kept < 20 && size + bytes <= 16L * 1024 * 1024) {
                size += bytes
                kept++
            } else group.forEach { it.delete() }
        }
    }

    private fun Sample.csv(origin: Long): String {
        // 手机时间戳只有低 32 位，先用有符号差值消除回绕，再累加年龄。
        val age = (at.toInt() - timestamp).coerceAtLeast(0).toLong()
        val active = sent && flags and (Protocol.FLAG_LINK_PROBE or Protocol.FLAG_RELEASE) == 0 &&
            controlAge + age <= Protocol.CONTROL_LIMIT_MS
        val calibrated = flags and Protocol.FLAG_CALIBRATED != 0
        val yoke = active && calibrated && flags and Protocol.FLAG_YOKE_ENABLED != 0 &&
            sampleAge + age <= Protocol.SAMPLE_LIMIT_MS
        val flight = received && systemFlags and 1 != 0 && observedMs < 1500
        val engine = flight && engineAge + observedMs < 500 &&
            engineFlags and Protocol.ENGINE_MODEL_MISMATCH == 0
        val levers = engine && engineFlags and Protocol.ENGINE_LEVERS_VALID != 0
        val n1 = engine && engineFlags and Protocol.ENGINE_N1_VALID != 0
        fun axis(valid: Boolean, value: Int) = if (valid) Protocol.axisFromWire(value) * 100 else null
        fun status(mask: Int) = if (received && observedMs < 500 &&
            systemFlags and Protocol.SYSTEM_THROTTLE_STATUS != 0) systemFlags and mask != 0 else null
        return listOf(at - origin, channel, seq.takeIf { sent }, timestamp.takeIf { sent }, ack,
            aircraft.takeIf { sent }, flags.takeIf { sent }, systemFlags.takeIf { received }, engineFlags.takeIf { received },
            age.takeIf { sent }, controlAge.takeIf { sent }, sampleAge.takeIf { sent },
            rtt.takeIf { it >= 0 }, pending.takeIf { it >= 0 }, axis(yoke, elevator), axis(yoke, aileron),
            axis(active && (calibrated || buttons and Protocol.BUTTON_TOUCH_RUDDER != 0), rudder),
            axis(active && flags and Protocol.FLAG_THROTTLE_ENGAGED != 0, throttle),
            (buttons and 0x100 != 0).takeIf { active }, (left * 100).takeIf { levers }, (right * 100).takeIf { levers },
            n1Left.takeIf { n1 }, n1Right.takeIf { n1 }, speed.takeIf { flight }, altitude.takeIf { flight },
            verticalSpeed.takeIf { flight }, status(Protocol.SYSTEM_THROTTLE_WRITING), status(Protocol.SYSTEM_THROTTLE_REARM),
            down.takeIf { received }, observedMs.takeIf { received }, engineAge.takeIf { received })
            .joinToString(",") { if (it == null || it is Float && !it.isFinite()) "" else it.toString() }
    }

    private companion object {
        const val BEFORE = 30_000L
        const val AFTER = 15_000L
        const val STEP = 20L
        const val CAPACITY = 2251 // (BEFORE + AFTER) / STEP + 1
        val stamp: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmssSSS'Z'", Locale.ROOT)
            .withZone(ZoneOffset.UTC)
        val owned = Regex("""AirYoke-Phone-\d{8}T\d{9}Z-[0-9a-f]{8}\.(csv|txt)""")
        val privateText = Regex("""(?i)session|\d{5,}|(?:\d{1,3}\.){3}|(?:[0-9a-f]{0,4}:){2}""")
        val writer = ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, ArrayBlockingQueue(2),
            java.util.concurrent.ThreadFactory { job ->
                Thread(job, "incident-writer").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
            })
    }
}
