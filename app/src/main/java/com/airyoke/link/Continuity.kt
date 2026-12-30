package com.airyoke.link

/** 两端通过已配对的加密 RFCOMM 通道协商能力。旧版只会原样回显 offer。 */
internal object Continuity {
    const val OFFER = 0x41594339
    const val SUPPORT = 0x43594139
    const val ENROLL = 1
    const val BEAT = 2
    const val CLAIM = 3
    const val CONTROL = 4
    const val WARMING = 5
    const val STABLE_MS = 5000
    const val COOLDOWN_MS = 10000

    fun route(channel: LinkManager.Channel) = when (channel) {
        LinkManager.Channel.BLUETOOTH -> 1
        LinkManager.Channel.ADB_REVERSE_TCP -> 2
        LinkManager.Channel.USB_TETHER_UDP -> 3
        LinkManager.Channel.NONE -> 0
    }
}

/** 仅在 LinkManager 锁下使用。往返、波动与连续慢包分别跟踪，单次慢包不触发交接。 */
internal class RouteQuality {
    var smoothed = -1
        private set
    var jitter = 0
        private set
    var slow = 0
        private set
    private var last = -1
    fun measure(ms: Int) {
        if (last >= 0) jitter = (jitter * 3 + kotlin.math.abs(last - ms) + 2) / 4
        smoothed = if (last < 0) ms else (smoothed * 3 + ms + 2) / 4
        last = ms
        slow = if (ms >= 120) minOf(10, slow + 1) else 0
    }
    fun betterThan(active: RouteQuality) = active.smoothed >= 0 &&
        smoothed + jitter + 20 < active.smoothed + active.jitter
}

/** 备用回包不得进入 LinkHealth、座舱或控制状态。每次确认都要匹配实际发出的探测。 */
internal class StandbyHealth {
    private val sent = LongArray(16) { -1 }
    private val seqs = IntArray(16)
    private var cursor = 0
    private var lastSeq: Int? = null
    private var remoteReady = false
    var echo = 0
        private set
    var lastReply = -1L
        private set
    var goodSince = -1L
        private set
    var consecutive = 0
        private set
    val quality = RouteQuality()
    var latest: Protocol.Telemetry? = null
        private set

    fun sending(seq: Int, time: Long) {
        val slot = cursor++ and 15
        seqs[slot] = seq
        sent[slot] = time
    }

    fun accept(t: Protocol.Telemetry, time: Long): Boolean {
        if (lastSeq?.let { t.ackSeq - it <= 0 || t.seq - echo <= 0 } == true) return false
        val slot = seqs.indices.firstOrNull { sent[it] >= 0 && seqs[it] == t.ackSeq &&
            sent[it].toInt() == t.echoTimestampMs } ?: return false
        val ms = time - sent[slot]
        if (ms !in 0..150L) return false
        if (lastReply < 0 || time - lastReply > 150 || ms > 100) {
            consecutive = 0
            goodSince = -1
        }
        if (ms <= 100) {
            if (goodSince < 0) goodSince = time
            consecutive = minOf(1000, consecutive + 1)
        }
        quality.measure(ms.toInt())
        remoteReady = t.proof?.kind == Continuity.BEAT
        echo = t.seq
        lastSeq = t.ackSeq
        lastReply = time
        latest = t
        return true
    }

    fun ready(now: Long) = remoteReady && consecutive >= 3 && now - lastReply in 0..110L &&
        quality.smoothed + quality.jitter <= 100
    fun stable(now: Long) = ready(now) && goodSince >= 0 && now - goodSince >= Continuity.STABLE_MS
}

internal class DualSession(key: ByteArray) {
    val seal = LinkSeal(key)
    var enrollment: ByteArray? = key
    var generation = 0
    var ownerEcho = 0
    var switchedAt = -1L
    var claiming = false
    var activeQuality = RouteQuality()
    var standby = StandbyHealth()
    var enrolled: Boolean = false
        private set
    fun confirmed(t: Protocol.Telemetry) {
        enrollment = null
        enrolled = true
        claiming = false
        ownerEcho = t.seq
    }
    fun switch(now: Long) {
        generation++
        switchedAt = now
        claiming = true
        ownerEcho = standby.echo
        activeQuality = standby.quality
        standby = StandbyHealth()
    }
    fun protect(state: Protocol.State, channel: LinkManager.Channel): Protocol.State {
        val route = Continuity.route(channel)
        val secret = enrollment
        if (secret != null) {
            check(channel == LinkManager.Channel.BLUETOOTH && state.flags and Protocol.FLAG_LINK_PROBE != 0)
            return state.copy(proof = LinkProof(Continuity.ENROLL, route, 0, 0, secret))
        }
        return seal.sign(state, if (claiming) Continuity.CLAIM else Continuity.CONTROL,
            route, generation, ownerEcho)
    }
}
