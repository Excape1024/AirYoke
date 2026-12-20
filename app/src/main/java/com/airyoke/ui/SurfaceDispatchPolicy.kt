package com.airyoke.ui

/**
 * 控制画布 WebView 帧分发节奏：
 * 1. 严格维持单批在途，避免渲染进程变慢时堆积或阻塞原生飞控；
 * 2. 触摸事件到达时立刻冲刷（或在途回调返回后立刻排空），消除 20 ms 轮询排队延迟；
 * 3. 状态与事件均静止且无弹层动画时，将冗余 IPC 从 50 Hz 降至 1 Hz 保活。
 */
internal class SurfaceDispatchPolicy(
    private val idleHeartbeatMs: Long = 1000L,
    private val overlayPollMs: Long = 16L,
) {
    private var lastSentMs = Long.MIN_VALUE
    private var pendingAfterReply = false

    fun shouldSend(
        nowMs: Long,
        firstFrame: Boolean,
        overlayOpen: Boolean,
        hasQueuedEvents: Boolean,
        stateChanged: Boolean,
    ): Boolean {
        if (firstFrame || hasQueuedEvents || stateChanged) return true
        val elapsed = if (lastSentMs == Long.MIN_VALUE) Long.MAX_VALUE else nowMs - lastSentMs
        if (overlayOpen) return elapsed >= overlayPollMs
        return elapsed >= idleHeartbeatMs
    }

    fun markSent(nowMs: Long) {
        lastSentMs = nowMs
        pendingAfterReply = false
    }

    /** 触摸或交互事件入队时调用：若当前空闲则返回 true 立即冲刷，否则登记回调排空。 */
    fun requestImmediateFlush(inFlight: Boolean): Boolean {
        if (inFlight) {
            pendingAfterReply = true
            return false
        }
        return true
    }

    /** 在途 evaluateJavascript 回调返回时调用：若期间有新事件或登记排空则返回 true。 */
    fun shouldDrainAfterReply(hasQueuedEvents: Boolean): Boolean {
        val drain = pendingAfterReply || hasQueuedEvents
        pendingAfterReply = false
        return drain
    }

    fun reset() {
        lastSentMs = Long.MIN_VALUE
        pendingAfterReply = false
    }
}
