package com.airyoke.core

/** 无回读接管：选择接管本身不发送旧目标，首次明确操作后才持续输出。 */
class GenericThrottle {
    var armed = false
        private set
    var writing = false
        private set

    fun arm() { armed = true; writing = false }
    fun move() { if (armed) writing = true }
    fun release() { armed = false; writing = false }
}

/** 通用襟翼使用实际档位，辅助字段最多表达 64 个位置。 */
object GenericFlaps {
    fun available(count: Int) = count in 2..64
    fun index(value: Float, count: Int): Int {
        require(available(count) && value.isFinite()) { "襟翼档位或目标无效" }
        return kotlin.math.round(value.coerceIn(0f, 1f) * (count - 1)).toInt()
    }
    fun fraction(index: Int, count: Int): Float =
        if (available(count)) index.coerceIn(0, count - 1).toFloat() / (count - 1) else 0f
}
