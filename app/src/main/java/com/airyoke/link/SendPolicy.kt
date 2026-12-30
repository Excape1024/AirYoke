package com.airyoke.link

/** 纯逻辑调度：重要变化立即发送，辅助变化限等 40ms，无操纵时只发 5Hz 保活。 */
class SendPolicy {
    private var last: Protocol.State? = null
    private var sentAt = Long.MIN_VALUE / 2
    private var nextAxis = 0L
    fun due(state: Protocol.State, now: Long) = waitMs(state, now) == 0L

    fun idle(state: Protocol.State) = !continuous(state) && state.command == 0 &&
        state.buttons == 0 && state.flags and (Protocol.FLAG_LINK_PROBE or Protocol.FLAG_RELEASE) == 0

    private fun continuous(state: Protocol.State) =
        state.flags and (Protocol.FLAG_YOKE_ENABLED or Protocol.FLAG_THROTTLE_ENGAGED) != 0 ||
            state.rudder != 0 || state.steering != 0 || state.buttons and 0x100 != 0

    fun waitMs(state: Protocol.State, now: Long, axisMs: Int = 10, idleMs: Int = 200): Long {
        val old = last ?: return 0L
        val important = state.flags != old.flags || state.throttle != old.throttle ||
            state.commandId != old.commandId || state.command != old.command || state.steering != old.steering ||
            state.rudder != old.rudder || (state.buttons xor old.buttons) and (0x140 or Protocol.BUTTON_TOUCH_RUDDER) != 0
        if (important) return 0L
        val auxiliary = state.command != 0 || state.buttons != old.buttons || state.aux != old.aux || state.buttons and 0x7E40 != 0
        val deadline = when {
            continuous(state) && axisMs != 10 -> sentAt + axisMs
            state.flags and Protocol.FLAG_YOKE_ENABLED != 0 && !auxiliary &&
                state.timestampMs != old.timestampMs -> {
                // 传感器与发送周期并非同相。收到下一份 100 Hz 样本可提前至多 2 毫秒，
                // 同一份样本最多等到周期后 4 毫秒。刹车、释放等重要变化不等待。
                val sampleStep = (state.timestampMs - state.sampleAgeMs) - (old.timestampMs - old.sampleAgeMs)
                when (sampleStep) {
                    10 -> maxOf(sentAt + 8, nextAxis - 2)
                    0 -> nextAxis + 4
                    else -> maxOf(sentAt + 8, nextAxis)
                }
            }
            continuous(state) -> maxOf(sentAt + 8, nextAxis)
            auxiliary || state.flags and (Protocol.FLAG_LINK_PROBE or Protocol.FLAG_RELEASE) != 0 -> sentAt + 40
            else -> sentAt + idleMs
        }
        return (deadline - now).coerceAtLeast(0)
    }

    fun sent(state: Protocol.State, now: Long) {
        // 提前唤醒不能把下一周期同步提前，否则一次次提前会把 100 Hz 推高。
        // 大幅错过周期时丢弃旧时间表，只发当前快照。
        nextAxis = if (continuous(state) && last?.let(::continuous) == true && now - nextAxis in -2L..4L)
            nextAxis + 10 else now + 10
        last = state
        sentAt = now
    }
}
