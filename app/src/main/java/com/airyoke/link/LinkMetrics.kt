package com.airyoke.link

/** 保存最近 512 个有效样本。只在查看诊断时复制并排序，不在收发循环扫描历史。 */
internal class SampleWindow {
    private val samples = IntArray(512)
    private var cursor = 0
    private var size = 0
    fun add(ms: Int) {
        samples[cursor] = ms
        cursor = (cursor + 1) % samples.size
        size = minOf(size + 1, samples.size)
    }
    fun summary(): String {
        if (size == 0) return "等待测量"
        val sorted = samples.copyOf(size).apply { sort() }
        fun p(percent: Int) = sorted[(size * percent - 1) / 100]
        return "${p(50)} / ${p(95)} / ${p(99)} 毫秒"
    }
}

internal class LinkMetrics {
    val rtt = SampleWindow()
    val spacing = SampleWindow()
    val samples = SampleWindow()
    var rejected = 0L
    var stale = 0L
    var adbBackoffFrames = 0L
    var throttleStops = 0
    var lastThrottleStop = "无"
    var pauses = 0
    var renewals = 0
    var reconnects = 0
    var reason = "无"
    private var interruption: Long? = null
    private var disconnected = false
    private var lastRecovery: Long? = null
    private var lastSent: Long? = null
    private var hasLinked = false
    fun sent(state: Protocol.State, time: Long) {
        lastSent?.let { spacing.add((time - it).toInt()) }
        lastSent = time
        if (state.flags and Protocol.FLAG_YOKE_ENABLED != 0) samples.add(state.sampleAgeMs)
    }
    fun interrupted(time: Long, why: String, closed: Boolean) {
        reason = why
        lastSent = null
        if (!hasLinked) return
        if (interruption == null) interruption = time
        if (closed) disconnected = true
    }
    fun confirmed(time: Long) {
        hasLinked = true
        if (disconnected) reconnects++
        disconnected = false
        interruption?.let { lastRecovery = time - it }
        interruption = null
    }
    fun describe(time: Long, h: LinkHealth?): String {
        val ages = if (h == null || h.phase == LinkHealth.Phase.PROBING) "等待确认"
            else "${time - h.lastProgress} / ${time - h.lastTelemetry} 毫秒"
        val recovery = if (interruption != null) "恢复中" else lastRecovery?.let { "$it 毫秒" } ?: "无"
        return "距上行确认 / 遥测　$ages\n" +
            "保护暂停 $pauses 次　原通道重握手 $renewals 次　重连成功 $reconnects 次\n" +
            "最近异常　$reason　恢复耗时　$recovery\n" +
            "过期输入 $stale 帧　无效回包 $rejected 帧\n" +
            "ADB 减量期间发送 $adbBackoffFrames 帧\n" +
            "油门保护 $throttleStops 次　最近原因 $lastThrottleStop\n\n" +
            "最近样本　中位数 / P95 / P99\n" +
            "有效确认往返　${rtt.summary()}\n发包间隔　${spacing.summary()}\n采样到发送　${samples.summary()}"
    }
}
