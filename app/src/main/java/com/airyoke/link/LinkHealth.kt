package com.airyoke.link

/**
 * 由连接管理器串行调用。下行序号代表收到遥测，上行确认必须匹配本次真正发出的帧。
 * 手机和电脑无需对时，全部时差都用手机单调时钟。序号比较允许有符号整数回绕。
 */
internal class LinkHealth(val session: Int, private val opened: Long) {
    enum class Phase { PROBING, ACTIVE, HOLD }
    enum class Action { KEEP, RELEASE, RENEW, REOPEN }
    var phase = Phase.PROBING
        private set
    var lastProgress = opened
        private set
    var lastTelemetry = opened
        private set
    var rtt = -1
        private set
    var advanced = false
        private set
    private var lastDown: Int? = null
    private var lastUp: Int? = null
    private val times = LongArray(256) { -1 }
    private val sequences = IntArray(256)
    private val tags = IntArray(256)
    private var idle = false

    fun sending(frame: Protocol.State, time: Long, isIdle: Boolean) {
        val i = frame.seq and 255
        sequences[i] = frame.seq
        times[i] = time
        tags[i] = frame.flags
        idle = isIdle
    }

    /** 过期帧、别的会话和乱序回包不能让操纵恢复。重复确认只刷新下行。 */
    fun accept(t: Protocol.Telemetry, time: Long): Boolean {
        advanced = false
        if (t.ackSession != session || lastDown?.let { t.seq - it <= 0 } == true) return false
        val i = t.ackSeq and 255
        val sent = times[i]
        if (sent < 0 || sequences[i] != t.ackSeq || sent.toInt() != t.echoTimestampMs) return false
        val previous = lastUp
        if (previous != null && t.ackSeq - previous < 0) return false
        lastDown = t.seq
        lastTelemetry = time
        if (previous == t.ackSeq) return phase == Phase.ACTIVE
        if (time - sent !in 0L..Protocol.CONTROL_LIMIT_MS.toLong()) return false
        if (phase == Phase.PROBING && tags[i] and Protocol.FLAG_LINK_PROBE == 0) return false
        if (phase == Phase.HOLD && tags[i] and Protocol.FLAG_RELEASE == 0) return false
        lastUp = t.ackSeq
        lastProgress = time
        rtt = (time - sent).toInt()
        advanced = true
        phase = Phase.ACTIVE
        return true
    }

    fun action(time: Long, connected: Boolean, writingSince: Long): Action {
        if (!connected || writingSince >= 0 && time - writingSince >= 650) return Action.REOPEN
        if (phase == Phase.PROBING) return if (time - opened >= 1800) Action.REOPEN else Action.KEEP
        val gap = time - lastProgress
        if (phase == Phase.ACTIVE && gap >= (if (idle) 450 else 280)) {
            phase = Phase.HOLD
            // 只有进入保护后新发出的释放包才能让原会话恢复。
            times.fill(-1)
            return Action.RELEASE
        }
        // 电脑超过 500 毫秒未收包就会拒收旧会话。物理连接仍在时仅重做协议握手。
        if (phase == Phase.HOLD && gap >= 560) return Action.RENEW
        return Action.KEEP
    }

    /** 蓝牙有明显积压才减少重复轴帧。触控变化、释放、探测和恢复后的首帧不受限。 */
    fun interval(nextSeq: Int, time: Long): Int {
        val ack = lastUp ?: return 10
        if (phase != Phase.ACTIVE) return 10
        val outstanding = nextSeq - ack - 1
        return when {
            outstanding >= 12 && time - lastProgress >= 120 -> 40
            outstanding >= 7 && time - lastProgress >= 70 -> 20
            else -> 10
        }
    }
}

/** 连续失败时逐步拉开尝试间隔，健康连接意外断开后优先快速重试。 */
internal class RetrySchedule {
    private var failures = 0
    var next = 0L
        private set
    fun failed(time: Long) {
        next = time + (200L shl failures)
        failures = (failures + 1).coerceAtMost(4)
    }
    fun healthy() { failures = 0; next = 0 }
}
