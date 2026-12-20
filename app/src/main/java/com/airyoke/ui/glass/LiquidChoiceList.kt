package com.airyoke.ui.glass

import android.content.Context
import android.graphics.*
import android.view.*
import android.widget.LinearLayout
import com.airyoke.core.AircraftType
import com.airyoke.ui.Palette
import com.airyoke.ui.motion.*
import com.airyoke.ui.theme.alpha
import com.airyoke.ui.theme.mix
import kotlin.math.*

/** 顶栏与设置共用视觉和手势，调用方决定是切换机型还是仅更新草稿。 */
internal fun aircraftChoices(button: View, current: AircraftType, select: (AircraftType) -> Unit) {
    val sheet = GlassSheet(button,284,224,menu=true)
    val list = LiquidChoiceList(button.context,current) { type ->
        sheet.close { if (type != current) select(type) }
    }
    sheet.panel.add(list,4,4,276,216)
    sheet.show()
}

internal class LiquidChoiceList(context: Context, private val current: AircraftType,
                                private val commit: (AircraftType)->Unit) : LinearLayout(context) {
    private val d = resources.displayMetrics.density
    private val shader = LiquidGlassShader(d)
    private val gesture = ChoiceGesture(AircraftType.entries.size)
    private val time = FrameStep()
    private val center = Spring(current.ordinal.toFloat())
    private val lift = Spring()
    private val shape = JellyShape()
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val check = Path()
    private val titleFont = Typeface.create("sans-serif-medium",Typeface.NORMAL)
    private val rowHeight get() = height.toFloat()/childCount
    private var hover = -1
    private var pressedRow = -1
    private var pointerOffset = 0f
    private val captions = AircraftType.entries.map {
        when (it) {
            AircraftType.INIBUILDS -> "双杆回读  ·  CL / FLX / TOGA"
            AircraftType.FLYBYWIRE -> "双杆回读  ·  专用襟翼和驻车"
            AircraftType.GENERIC -> "仅显示油门目标  ·  反推依机型而定"
            AircraftType.F18 -> "前轮转向  ·  起落架  ·  配平"
        }
    }
    init {
        orientation = VERTICAL
        isClickable = true
        isMotionEventSplittingEnabled = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        AircraftType.entries.forEach { type ->
            // 保留各行独立的键盘与读屏入口，手指拖动由父层连续处理。
            val row = View(context).apply {
                contentDescription = type.title+"，"+captions[type.ordinal]
                isSelected = type == current
                isFocusable = true
                setOnClickListener { commit(type) }
                setOnFocusChangeListener { _,_ -> this@LiquidChoiceList.invalidate() }
            }
            addView(row,LayoutParams(-1,0,1f))
        }
    }
    override fun onInterceptTouchEvent(e: MotionEvent) = true
    private fun updateLens() {
        val i = gesture.candidate
        if (i>=0 && pressedRow >= 0 && i != pressedRow) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        pressedRow = i
        if (i>=0) center.target = gesture.position
        lift.target = if (i>=0) 1f else 0f
        invalidate()
    }
    private fun cancelTouch() {
        parent?.requestDisallowInterceptTouchEvent(false)
        gesture.cancel(); pressedRow = -1; lift.target = 0f; pointerOffset = 0f
        invalidate()
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat(); val h = height.toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                hover = -1
                gesture.start(event.getPointerId(0),event.x,event.y,w,h)
                if (gesture.candidate>=0) { center.snap(gesture.candidate.toFloat()); shape.snap() }
                pointerOffset = 0f
                updateLens()
            }
            MotionEvent.ACTION_MOVE -> {
                val i = event.findPointerIndex(gesture.pointer)
                if (i<0) cancelTouch() else {
                    val x = event.getX(i)
                    gesture.move(gesture.pointer,x,event.getY(i),w,h)
                    pointerOffset = ((x/w-.5f)*5*d).coerceIn(-2*d,2*d)
                    updateLens()
                }
            }
            MotionEvent.ACTION_POINTER_DOWN,MotionEvent.ACTION_CANCEL -> cancelTouch()
            MotionEvent.ACTION_UP -> {
                val index = gesture.finish(event.getPointerId(0),event.x,event.y,w,h)
                cancelTouch()
                if (index >= 0) {
                    center.target = index.toFloat()
                    getChildAt(index).performClick()
                    performClick()
                }
            }
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        if (gesture.pointer<0 && height>0) {
            hover = if (event.actionMasked==MotionEvent.ACTION_HOVER_EXIT) -1
                else (event.y/rowHeight).toInt().coerceIn(0,childCount-1)
            if (hover>=0) center.target = hover.toFloat()
            lift.target = if (hover>=0) .68f else 0f
            invalidate()
        }
        return super.dispatchHoverEvent(event)
    }
    override fun onDetachedFromWindow() {
        gesture.cancel()
        super.onDetachedFromWindow()
    }
    override fun dispatchDraw(canvas: Canvas) {
        if (width==0 || height==0) return
        val dt = time.next()
        val p = Palette.p
        val f = lift.step(dt,420f,.69f).coerceIn(0f,1f)
        val index = center.step(dt,860f,.85f).coerceIn(0f,childCount-1f)
        val stretch = shape.step(dt,center.velocity*rowHeight/d)
        val cy = (index+.5f)*rowHeight
        val cx = width*.5f+pointerOffset
        val hw = min(width*.5f-4*d,(width*.5f-(12f-8*f)*d)/stretch.pow(.36f))
        val hh = min(rowHeight*.64f,(rowHeight*(.37f+.107f*f))*stretch)
        val radius = min(hh,18*d+5*d*f)
        val over = if (gesture.pointer>=0) pressedRow else hover
        val sampling = f>.005f && LiquidGlassShader.enabled && canvas.isHardwareAccelerated
        fun plate(c: Canvas) {
            brush.style = Paint.Style.FILL
            if (f>.005f) {
                brush.color = alpha(p.primary,(if (sampling) .085f else .16f)*f)
                c.drawRoundRect(cx-hw,cy-hh,cx+hw,cy+hh,radius,radius,brush)
            }
            for (i in 0 until childCount) {
                val y = rowHeight*i
                if (i>0) {
                    brush.color = alpha(p.ink,.09f*(1f-f*(1f-abs(cy-y)/rowHeight).coerceAtLeast(0f)))
                    brush.strokeWidth = .7f*d
                    c.drawLine(18*d,y,width-18*d,y,brush)
                }
                val item = AircraftType.entries[i]
                val selected = item==current
                val focus = getChildAt(i).isFocused
                if (focus && over<0) {
                    brush.color = alpha(p.primary,.12f)
                    c.drawRoundRect(5*d,y+2*d,width-5*d,y+rowHeight-2*d,16*d,16*d,brush)
                }
                brush.typeface = titleFont; brush.textSize = 14*d
                brush.color = if (i==over || focus || selected && over<0) p.primary else p.ink
                c.drawText(item.title,18*d,y+22*d,brush)
                brush.typeface = Typeface.DEFAULT; brush.textSize = 11.5f*d
                brush.color = mix(p.muted,p.ink,.15f)
                c.drawText(captions[i],18*d,y+40*d,brush)
                if (selected) {
                    val x = width-27*d; val yc = y+rowHeight*.5f
                    brush.color = p.primary
                    c.drawCircle(x,yc,10*d,brush)
                    brush.style = Paint.Style.STROKE; brush.strokeWidth = 2*d
                    brush.strokeCap = Paint.Cap.ROUND; brush.strokeJoin = Paint.Join.ROUND
                    brush.color = p.onPrimary
                    check.rewind(); check.moveTo(x-4.5f*d,yc); check.lineTo(x-1.3f*d,yc+3.3f*d)
                    check.lineTo(x+4.8f*d,yc-3.1f*d)
                    c.drawPath(check,brush); brush.style = Paint.Style.FILL
                }
            }
        }
        if (sampling) {
            brush.color = alpha(p.ink,.07f*f)
            brush.setShadowLayer(6*d,0f,2*d,alpha(p.ink,.21f*f))
            canvas.drawRoundRect(cx-hw,cy-hh,cx+hw,cy+hh,radius,radius,brush)
            brush.clearShadowLayer()
            shader.first.place(cx,cy,hw,hh,radius,p.primary,.06f,f)
            shader.draw(canvas,width,height,Material.PICKER,p.card,strength=f) { plate(it) }
        } else plate(canvas)
        super.dispatchDraw(canvas)
        if (center.moving || lift.moving || shape.moving) postInvalidateOnAnimation()
    }
}
