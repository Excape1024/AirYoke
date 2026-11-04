package com.airyoke.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import com.airyoke.core.AxisMapping

/** 曲线与实时点共用实际轴映射函数，预览不向飞机发送指令。 */
class AxisCurveView(context: Context) : View(context) {
    var mapping = AxisMapping()
        set(value) { field = value; invalidate() }
    var angle: Float? = null
        set(value) { field = value; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val density = resources.displayMetrics.density
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = 16f * density
        val left = inset
        val right = width - inset
        val top = inset
        val bottom = height - inset
        val centerX = (left + right) / 2f
        val centerY = (top + bottom) / 2f
        fun x(degrees: Float) = centerX + degrees / 45f * (right - left) / 2f
        fun y(output: Float) = centerY - output * (bottom - top) / 2f
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(27, 43, 54)
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 10f * density, 10f * density, paint)
        paint.color = Color.rgb(44, 65, 71)
        canvas.drawRect(x(-mapping.deadzoneDeg), top, x(mapping.deadzoneDeg), bottom, paint)
        paint.color = Color.rgb(101, 122, 137)
        paint.strokeWidth = density
        canvas.drawLine(left, centerY, right, centerY, paint)
        canvas.drawLine(centerX, top, centerX, bottom, paint)
        path.reset()
        for (step in 0..180) {
            val degrees = step / 2f - 45f
            if (step == 0) path.moveTo(x(degrees), y(mapping.apply(degrees)))
            else path.lineTo(x(degrees), y(mapping.apply(degrees)))
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * density
        paint.color = Color.rgb(136, 221, 197)
        canvas.drawPath(path, paint)
        paint.style = Paint.Style.FILL
        angle?.let {
            paint.color = Color.rgb(255, 190, 108)
            canvas.drawCircle(x(it.coerceIn(-45f, 45f)), y(mapping.apply(it)), 5f * density, paint)
        }
        paint.textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics)
        paint.color = Color.LTGRAY
        canvas.drawText("−45°", left, height - 2f * density, paint)
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText("45°", right, height - 2f * density, paint)
        paint.textAlign = Paint.Align.LEFT
    }
}
