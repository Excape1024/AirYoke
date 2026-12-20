package com.airyoke.ui.glass

import kotlin.math.floor

/** 一次触摸只生成一个最终结果。位置用于绘制，候选行只在松手后提交。 */
internal class ChoiceGesture(private val count: Int) {
    var pointer = -1
        private set
    var candidate = -1
        private set
    var position = 0f
        private set

    fun start(id: Int, x: Float, y: Float, width: Float, height: Float) {
        pointer = id
        move(id,x,y,width,height)
    }
    fun move(id: Int, x: Float, y: Float, width: Float, height: Float) {
        if (pointer != id || id < 0) return
        if (x < 0 || x >= width || y < 0 || y >= height || !x.isFinite() || !y.isFinite()) {
            candidate = -1
            return
        }
        val row = y/height*count
        candidate = floor(row).toInt().coerceIn(0,count-1)
        val offset = row-candidate-.5f
        // 行中心轻吸附，越过分界时保持位置连续。
        position = (candidate + offset*(.56f + 1.76f*offset*offset)).coerceIn(0f,count-1f)
    }
    fun finish(id: Int, x: Float, y: Float, width: Float, height: Float): Int {
        if (pointer != id || id < 0) return -1
        move(id,x,y,width,height)
        val result = candidate
        cancel()
        return result
    }
    fun cancel() { pointer = -1; candidate = -1 }
}
