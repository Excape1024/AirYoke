package com.airyoke.ui

/**
 * 座舱画布玻璃渲染健康状态机：
 * 1) 区分「脚本尚未就绪("__pending__")」「上下文瞬态恢复("restoring")」「真正不支持 WebGL("degraded")」与「致命异常(连续 null)」。
 * 2) 优先等待并恢复真实 WebGL 液态玻璃，不在瞬态丢上下文或脚本初始化竞态时误报「液态玻璃不可用」。
 * 3) 仅在确认不支持或恢复超时时进入降级状态，且同一进程内最多提示一次，绝不循环弹提示。
 */
internal class CockpitGlassHealth(
    private val maxConsecutiveNulls: Int = 3,
    private val alreadyNotifiedDegraded: () -> Boolean = { false },
    private val markNotifiedDegraded: () -> Unit = {},
) {
    sealed class Outcome {
        data object Pending : Outcome()
        data object TransientNull : Outcome()
        data object WebGl : Outcome()
        data object Restoring : Outcome()
        data class Degraded(val reason: String, val shouldNotifyOnce: Boolean) : Outcome()
        data class FatalFallback(val reason: String) : Outcome()
    }

    private var consecutiveNulls = 0
    private var lastMode: String = "webgl"
    private var lastReason: String = ""

    fun onRawResult(raw: String?): Outcome? {
        if (raw == "\"__pending__\"") {
            return Outcome.Pending
        }
        if (raw == null || raw == "null") {
            consecutiveNulls++
            return if (consecutiveNulls >= maxConsecutiveNulls) {
                Outcome.FatalFallback("画布界面异常")
            } else {
                Outcome.TransientNull
            }
        }
        consecutiveNulls = 0
        return null
    }

    fun onGlassReport(mode: String?, reason: String?): Outcome {
        consecutiveNulls = 0
        val normalized = mode?.ifBlank { "webgl" } ?: "webgl"
        val why = reason?.ifBlank { "" } ?: ""
        lastMode = normalized
        lastReason = why
        return when (normalized) {
            "restoring" -> Outcome.Restoring
            "degraded" -> {
                val notify = !alreadyNotifiedDegraded()
                if (notify) markNotifiedDegraded()
                Outcome.Degraded(why.ifEmpty { "unsupported" }, notify)
            }
            else -> Outcome.WebGl
        }
    }

    fun currentMode(): String = lastMode
    fun currentReason(): String = lastReason

    fun reset() {
        consecutiveNulls = 0
    }
}
