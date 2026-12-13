package com.airyoke.link

/** 纯逻辑调度：重要变化立即发送，辅助变化限等 40ms，无操纵时只发 5Hz 保活。 */
class SendPolicy {
    private var last: Protocol.State? = null
    private var sentAt = Long.MIN_VALUE / 2
    fun due(state: Protocol.State, now: Long): Boolean {
        val old = last ?: return true
        val important = state.flags != old.flags || state.throttle != old.throttle ||
            state.commandId != old.commandId || state.command != old.command || state.steering != old.steering ||
            state.rudder != old.rudder || (state.buttons xor old.buttons) and (0x140 or Protocol.BUTTON_TOUCH_RUDDER) != 0
        if (important) return true
        val continuous = state.flags and (Protocol.FLAG_YOKE_ENABLED or Protocol.FLAG_THROTTLE_ENGAGED) != 0 ||
            state.rudder != 0 || state.steering != 0 || state.buttons and 0x100 != 0
        val auxiliary = state.command != 0 || state.buttons != old.buttons || state.aux != old.aux || state.buttons and 0x7E40 != 0
        val interval = if (continuous) 10 else if (auxiliary || state.flags and
            (Protocol.FLAG_LINK_PROBE or Protocol.FLAG_RELEASE) != 0) 40 else 200
        return now - sentAt >= interval
    }
    fun sent(state: Protocol.State, now: Long) { last = state; sentAt = now }
}
