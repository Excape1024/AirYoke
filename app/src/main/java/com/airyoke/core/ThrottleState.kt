package com.airyoke.core

/** 指令与反馈独立保存，位置回读绝不参与持续发送的目标计算。 */
class ThrottleState {
    var target = 0f
        private set
    var actual: Float? = null
        private set
    var feedbackFresh = false
        private set

    fun request(value: Float) {
        require(value.isFinite()) { "油门目标必须是有限数值" }
        target = value.coerceIn(-1f, 1f)
    }

    fun receive(value: Float?, fresh: Boolean) {
        feedbackFresh = fresh && value != null && value.isFinite() && value in -1f..1f
        if (feedbackFresh) actual = value
    }

    fun takeOver(): Boolean {
        if (!feedbackFresh || actual == null) return false
        request(actual!!)
        return true
    }

    fun reset() {
        target = 0f
        actual = null
        feedbackFresh = false
    }
}

/**
 * F/A-18E 断流时保留最后有效的双杆绘制位置，读数仍显示为不可用。
 * 仅用于座舱快照，不写入 ThrottleState、接管状态或控制包。
 */
internal class F18LeverDisplay {
    var left: Float? = null
        private set
    var right: Float? = null
        private set

    fun update(first: Float?, second: Float?) {
        if (first == null || second == null || first !in 0f..1f || second !in 0f..1f) return
        left = first
        right = second
    }

    fun clear() { left = null; right = null }

    // 刚接管但还没有主动拖动时，显示座舱杆位，不显示上次的触控目标。
    fun manualPosition(writing: Boolean, target: Float): Float =
        if (writing) target else left ?: 0f
}
