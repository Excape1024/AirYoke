package com.airyoke.ui

import android.content.Context
import android.graphics.Canvas
import com.airyoke.ui.theme.alpha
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
        val inset = 19f * density
        val left = inset
        val right = width - inset
        val top = 43f*density
        val bottom = height - 46f*density
        val centerX = (left + right) / 2f
        val centerY = (top + bottom) / 2f
        fun x(degrees: Float) = centerX + degrees / 45f * (right - left) / 2f
        fun y(output: Float) = centerY - output * (bottom - top) / 2f
        paint.style = Paint.Style.FILL
        paint.color = Palette.p.block
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 20f * density, 20f * density, paint)
        paint.color = alpha(Palette.p.primary,.08f)
        canvas.drawRect(x(-mapping.deadzoneDeg), top, x(mapping.deadzoneDeg), bottom, paint)
        paint.color = alpha(Palette.p.ink,.14f)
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
        paint.strokeWidth = 2.4f * density
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = Palette.p.primary
        canvas.drawPath(path, paint)
        paint.style = Paint.Style.FILL
        angle?.let {
            paint.color = Palette.p.card
            canvas.drawCircle(x(it.coerceIn(-45f,45f)),y(mapping.apply(it)),7f*density,paint)
            paint.color = Palette.p.amber
            canvas.drawCircle(x(it.coerceIn(-45f, 45f)), y(mapping.apply(it)), 5f * density, paint)
        }
    }
}
