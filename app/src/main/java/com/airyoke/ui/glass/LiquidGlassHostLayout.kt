package com.airyoke.ui.glass

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatTextView
import androidx.appcompat.widget.AppCompatToggleButton
import com.airyoke.R
import com.airyoke.ui.*
import com.airyoke.ui.motion.*
import com.airyoke.ui.theme.*
import com.airyoke.ui.theme.alpha as withOpacity
import kotlin.math.*

class InfoText @JvmOverloads constructor(c: Context, attrs: AttributeSet? = null) : AppCompatTextView(c,attrs), Themed {
    // 遥测每 20 毫秒刷新，内容相同时保留原显示列表和排版。
    override fun setText(text: CharSequence?, type: android.widget.TextView.BufferType?) {
        if (text is String && text == getText()) return
        super.setText(text,type)
    }
    var tone = ""
        set(value) { if (field != value) { field = value; recolor() } }
    override fun recolor() {
        val p = Palette.p
        setTextColor(when (tone) {
            "ok" -> p.green
            "warn" -> p.amber
            "danger" -> p.red
            "accent" -> p.primary
            else -> if (id == R.id.flightText || tag == "ink") p.ink else p.muted
        })
        if (tag == "chip") background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 60f * resources.displayMetrics.density
            setColor(withOpacity(p.block,.94f))
        }
    }
}

/** 所有按钮复用原生的按下、长按、无障碍与选中语义，绘制时才做弹性变换。 */
class GlassButton @JvmOverloads constructor(c: Context, attrs: AttributeSet? = null) : AppCompatToggleButton(c,attrs) {
    private val d = resources.displayMetrics.density
    private val medium = Typeface.create("sans-serif-medium",Typeface.NORMAL)
    private var lines = emptyList<String>()
    private var lastValue: String? = null
    private val press = Spring()
    private val hover = Spring()
    private val active = Spring()
    private val arrow = Spring()
    private val dx = Spring()
    private val dy = Spring()
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var peak = false
    private var drawn = false
    private var pressWasDown = false
    private var color = 0
    private var ink = 0
    private var sx = 1f
    private var sy = 1f
    private var downX = 0f
    private var downY = 0f
    // 遥测每 20 毫秒刷新，内容相同时保留原显示列表和排版。
    override fun setText(text: CharSequence?, type: android.widget.TextView.BufferType?) {
        if (text is String && text == getText()) return
        super.setText(text,type)
    }
    override fun setEnabled(enabled: Boolean) {
        if (enabled == isEnabled) return
        super.setEnabled(enabled)
        refreshGroup()
    }
    private val isSwitch get() = id == R.id.yokeEngaged || id == R.id.throttleTakeover ||
        id == R.id.parkingBrake || id == R.id.spoilerArm
    var strongInk = false
        set(v) { if (v!=field) { field=v; refreshGroup() } }
    var lit = false
        set(v) { if (v != field) { field = v; refreshGroup() } }
    var connected = false
        set(v) { if (v != field) { field = v; refreshGroup() } }
    var title = ""
        set(v) { field = v; text = v; refreshGroup() }
    var expanded = false
        set(v) { field = v; refreshGroup() }

    init {
        background = null
        buttonDrawable = null
        stateListAnimator = null
        isAllCaps = false
        minWidth = 0; minHeight = 0; minimumWidth = 0; minimumHeight = 0
        setPadding(0,0,0,0)
        isSaveEnabled = false
        isSoundEffectsEnabled = true
    }
    private fun refreshGroup() { (parent as? View)?.invalidate(); invalidate() }
    override fun toggle() { if (isSwitch) super.toggle() }
    override fun getAccessibilityClassName() = if (isSwitch) "android.widget.ToggleButton" else "android.widget.Button"
    override fun drawableStateChanged() {
        super.drawableStateChanged()
        if (isPressed && !pressWasDown) peak = true
        pressWasDown = isPressed
        refreshGroup()
    }
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        val handled = super.dispatchTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y
                if (!isEnabled) { dx.target = 0f; dy.target = 0f; peak = false }
            }
            MotionEvent.ACTION_MOVE -> {
                if (isPressed && isEnabled) {
                    dx.target = 5*d*tanh((e.x-downX)/(24*d))
                    dy.target = 5*d*tanh((e.y-downY)/(24*d))
                } else {
                    // 手指滑出命中区后立即取消按压形变与拉扯，避免边界抖动或误弹起。
                    dx.target = 0f; dy.target = 0f; peak = false
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                dx.target = 0f; dy.target = 0f
                if (e.actionMasked == MotionEvent.ACTION_CANCEL || !isPressed) peak = false
            }
        }
        refreshGroup()
        return handled
    }

    internal fun prepare(a: Drop, dt: Float): Boolean {
        val p = Palette.p
        val down = isPressed && isEnabled
        if (!isEnabled) peak = false
        if (!down) { dx.target = 0f; dy.target = 0f }
        press.target = if (down || peak) 1f else 0f
        hover.target = if (isHovered && isEnabled) 1f else 0f
        active.target = if (isChecked || lit || id == R.id.brakeButton && down) 1f else 0f
        arrow.target = if (expanded) 1f else 0f
        if (!drawn) { active.snap(active.target); drawn = true }
        val lift = press.step(dt,290f,.50f).coerceIn(0f,1.15f)
        if (lift > .95f) peak = false
        val over = hover.step(dt,195f,.64f).coerceIn(0f,1f)
        val amount = active.step(dt,280f,.8f).coerceIn(0f,1f)
        arrow.step(dt,240f,.8f); dx.step(dt,280f,.67f); dy.step(dt,280f,.67f)
        val growth = 1f + (34*d/max(width,height).coerceAtLeast(1)).coerceIn(.16f,.28f)*lift + .12f*over*(1-lift)
        val squeeze = 1f + .014f*(abs(dx.x)-abs(dy.x))/d
        sx = growth*squeeze; sy = growth/squeeze
        color = when (id) {
            R.id.parkingBrake -> p.amber
            R.id.apDisconnectButton -> p.red
            R.id.gearButton -> p.green
            else -> p.primary
        }
        val foreground = mix(p.ink,Palette.optics.activeInk(p,color,LiquidGlassShader.enabled),amount)
        ink = when {
            !isEnabled -> mix(p.ink,p.muted,.80f)
            strongInk && LiquidGlassShader.enabled -> if (Palette.optics.c<.36f) p.onPrimary else p.ink
            else -> foreground
        }
        val topRow = (parent as? View)?.tag == "top"
        val pad = if (topRow) 3*d else 2*d
        val hh = if (topRow) min(19*d,height*.5f-2*d) else height*.5f-pad
        val hw = width*.5f-pad
        val radius = if (id == R.id.brakeButton) 30*d*min(sx,sy)
            else if (id == R.id.apDisconnectButton) 24*d*min(sx,sy)
            else hh*sy
        a.place(left+width*.5f+dx.x,top+height*.5f+dy.x,hw*sx,hh*sy,radius,color,amount,lift,over)
        val moving = press.moving || hover.moving || active.moving || dx.moving || dy.moving || arrow.moving || peak
        if (moving) postInvalidateOnAnimation()
        return moving
    }

    internal fun well(c: Canvas, a: Drop, topRow: Boolean) {
        val p = Palette.p
        val x = left+width*.5f; val y = top+height*.5f
        val w = width*.5f-(if (topRow) 8 else 6)*d
        val h = if (topRow) 14*d else height*.5f-6*d
        if (w<=0 || h<=0) return
        val r = minOf(w,h,a.r)
        brush.style = Paint.Style.FILL
        val base = if (topRow) mix(p.page,p.inset,.65f) else p.inset
        brush.color = mix(base,color,a.active*(if (strongInk) .72f else .55f))
        c.drawRoundRect(x-w,y-h,x+w,y+h,r,r,brush)
        brush.strokeWidth = d
        brush.color = withOpacity(p.muted,.19f)
        when {
            topRow -> c.drawLine(x-w+6*d,y,x+w-6*d,y,brush)
            id == R.id.brakeButton -> {
                brush.strokeWidth = 2.4f*d
                brush.color = withOpacity(mix(p.muted,p.primary,a.active),.32f+a.active*.48f)
                for (i in 0..5) {
                    val yy = y+(if (i<3) -.79f+i*.17f else .45f+(i-3)*.17f)*h
                    c.drawLine(x-w*.70f,yy,x+w*.70f,yy,brush)
                }
            }
            id == R.id.apDisconnectButton || id == R.id.parkingBrake || id == R.id.spoilerArm -> {
                val ap = id == R.id.apDisconnectButton
                for (i in -5..5) {
                    val xx = x+i*w*.13f
                    c.drawLine(xx,y-h+2*d,xx+if (ap) 4*d else 0f,y-h+7*d,brush)
                    c.drawLine(xx,y+h-7*d,xx+if (ap) 4*d else 0f,y+h-2*d,brush)
                }
                brush.color = if (ap && isEnabled) p.red else mix(mix(p.inset,p.muted,.35f),color,a.active)
                c.drawRoundRect(x-w*.53f,y+h-7*d,x+w*.53f,y+h-1.5f*d,3*d,3*d,brush)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val p = Palette.p
        val w = width/d; val h = height/d
        canvas.save()
        canvas.translate(width*.5f+dx.x,height*.5f+dy.x)
        canvas.scale(d*(1+(sx-1)*.34f),d*(1+(sy-1)*.34f))
        brush.style = Paint.Style.STROKE
        brush.strokeCap = Paint.Cap.ROUND; brush.strokeJoin = Paint.Join.ROUND
        brush.strokeWidth = 1.8f
        var indent = 0f
        var limit = w-12
        val x = -w*.5f + min(21f,w*.27f)
        when (id) {
            R.id.aircraftSelector -> {
                brush.style = Paint.Style.FILL; brush.color = p.primary
                canvas.drawRoundRect(x-12,-12f,x+12,12f,8f,8f,brush)
                canvas.save(); canvas.translate(x,0f); canvas.rotate(37f)
                brush.color = p.onPrimary
                path.reset(); path.moveTo(0f,-9f)
                for ((px,py) in plane) path.lineTo(px,py)
                path.close(); canvas.drawPath(path,brush); canvas.restore()
                brush.style = Paint.Style.STROKE; brush.color = p.muted
                canvas.save(); canvas.translate(w*.5f-19,0f); canvas.rotate(180*arrow.x)
                canvas.drawLine(-4f,-2f,0f,2f,brush); canvas.drawLine(0f,2f,4f,-2f,brush); canvas.restore()
                limit = w-70f; indent = 5f
            }
            R.id.calibrateButton -> {
                brush.color = p.green
                canvas.drawCircle(x,0f,6f,brush)
                for (i in 0..3) { canvas.drawLine(x,-8.5f,x,-4f,brush); canvas.rotate(90f,x,0f) }
                indent = 10f; limit = w-36
            }
            R.id.settingsButton -> {
                brush.color = ink
                for (i in listOf(-1,1)) {
                    val cy = 3.8f*i; val cx = x-3*i
                    canvas.drawLine(x-7,cy,cx-2.3f,cy,brush); canvas.drawLine(cx+2.3f,cy,x+7,cy,brush)
                    canvas.drawCircle(cx,cy,2.2f,brush)
                }
                indent = 10f; limit = w-36
            }
            R.id.connectionButton -> {
                brush.style = Paint.Style.FILL; brush.color = if (connected) p.green else p.muted
                canvas.drawCircle(x-1f,0f,3.8f,brush); indent = 6f; limit = w-26
            }
            else -> if (isChecked && (parent as? View)?.tag == "top") {
                brush.style = Paint.Style.FILL; brush.color = ink
                canvas.drawCircle(x-5,0f,3f,brush); indent = 4f; limit = w-26
            }
        }
        brush.style = Paint.Style.FILL; brush.color = ink
        brush.textAlign = Paint.Align.CENTER
        brush.typeface = medium
        val value = if (title.isNotEmpty()) title else text.toString()
        if (value != lastValue) { lines = value.split('\n'); lastValue = value }
        val brake = id == R.id.brakeButton
        val font = when {
            brake -> min(20f,h*.24f)
            id == R.id.trimMinus || id == R.id.trimPlus || id == R.id.gearButton || id == R.id.nwsButton -> 11.5f
            else -> 13.5f
        }
        brush.textSize = font
        val widest = lines.maxOf { brush.measureText(it) }.coerceAtLeast(1f)
        brush.textSize = font * min(1f,limit.coerceAtLeast(1f)/widest)
        lines.forEachIndexed { i,line ->
            val y = (i-(lines.size-1)*.5f)*brush.textSize*1.25f + if (brake && h>63) -6f else 0f
            canvas.drawText(line,indent,y-(brush.ascent()+brush.descent())*.5f,brush)
        }
        if (brake && h>63) {
            brush.textSize = 10.5f
            canvas.drawText(if (isPressed) "制动中" else "按住",0f,17f,brush)
        }
        canvas.restore()
    }
    private companion object {
        val plane = listOf(1.3f to -6f,1.5f to -2f,8f to 2f,8f to 3.4f,1.5f to 1.5f,1f to 5.5f,
            3.5f to 7.5f,3.5f to 8.3f,0f to 7.5f,-3.5f to 8.3f,-3.5f to 7.5f,-1f to 5.5f,
            -1.5f to 1.5f,-8f to 3.4f,-8f to 2f,-1.5f to -2f,-1.3f to -6f)
    }
}

class LiquidGlassHostLayout @JvmOverloads constructor(c: Context, attrs: AttributeSet? = null) : LinearLayout(c,attrs), Themed {
    private val d = resources.displayMetrics.density
    private val time = FrameStep()
    private val buttons = ArrayList<GlassButton>()
    private val glass by lazy { LiquidGlassShader(d,childrenCount()) }
    private fun childrenCount() = (0 until childCount).count { getChildAt(it) is GlassButton }.coerceAtLeast(1)
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wave = Path()
    private val history = FloatArray(36)
    private var samples = 0
    private var last = 0L
    private var wash: Shader? = null
    private var dawn: Shader? = null
    private var waveFill: Shader? = null
    private val castsShadow get() = tag=="hero" || tag=="arm" || tag=="card"
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (castsShadow) {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) {
                    o.setRoundRect(0,0,v.width,v.height,min(26*d,v.width*.24f))
                    o.alpha = .56f
                }
            }
            elevation = 5*d
            outlineAmbientShadowColor = 0xff293a53.toInt()
            outlineSpotShadowColor = 0xff1a2a43.toInt()
        }
    }
    init { setWillNotDraw(false); clipChildren = false; clipToPadding = false; isMotionEventSplittingEnabled = true }
    fun thrust(value: Float?, now: Long) {
        if (value == null || !value.isFinite()) {
            if (samples > 0) { samples = 0; invalidate() }
            return
        }
        if (now-last < 105) return
        last = now
        history.copyInto(history,0,1)
        history[history.lastIndex] = value.coerceIn(0f,1f)
        samples = min(history.size,samples+1)
        invalidate()
    }
    override fun recolor() { wash = null; dawn = null; waveFill = null }
    override fun onSizeChanged(w: Int,h: Int,ow: Int,oh: Int) { super.onSizeChanged(w,h,ow,oh); recolor() }
    override fun onDraw(canvas: Canvas) = paintSurface(canvas)
    private fun paintSurface(canvas: Canvas) {
        val p = Palette.p
        val w = width.toFloat(); val h = height.toFloat()
        if (tag == "page") {
            canvas.drawColor(p.page)
            if (dawn == null) dawn = LinearGradient(0f,0f,0f,96*d,
                intArrayOf(withOpacity(p.primary,.115f),withOpacity(p.primary,.045f),withOpacity(p.primary,0f)),
                floatArrayOf(0f,.52f,1f),Shader.TileMode.CLAMP)
            brush.shader = dawn
            canvas.drawRect(0f,0f,w,96*d,brush)
            brush.shader = null
            return
        }
        if (tag != "card" && tag != "hero" && tag != "arm") return
        val r = min(26*d,w*.24f)
        brush.color = p.card; brush.style = Paint.Style.FILL
        canvas.drawRoundRect(0f,0f,w,h,r,r,brush)
        if (tag == "arm") {
            brush.color = withOpacity(p.ink,.09f); brush.strokeWidth = d
            canvas.drawLine(12*d,h-64*d,w-12*d,h-64*d,brush)
        }
        if (tag != "hero" || w < 1f || h<1f) return
        if (wash == null) wash = RadialGradient(w*.79f,h*.19f,w*.7f,
            withOpacity(p.primary,.14f),withOpacity(p.primary,0f),Shader.TileMode.CLAMP)
        brush.shader = wash
        canvas.drawRoundRect(0f,0f,w,h,r,r,brush)
        brush.shader = null
        if (samples < 2) return
        wave.rewind()
        var px = 0f; var py = 0f
        for (i in history.size-samples..history.lastIndex) {
            val x = r*.42f+(w-r*.84f)*i/history.lastIndex
            val y = h-d*(10+history[i]*30)
            if (i == history.size-samples) wave.moveTo(x,y)
            else wave.quadTo(px,py,(px+x)*.5f,(py+y)*.5f)
            px=x; py=y
        }
        wave.lineTo(px,py)
        brush.style = Paint.Style.STROKE; brush.color = withOpacity(p.primary,.32f); brush.strokeWidth = d*1.5f
        canvas.drawPath(wave,brush)
        wave.lineTo(px,h-4*d)
        wave.lineTo(r*.42f+(w-r*.84f)*(history.size-samples)/history.lastIndex,h-4*d)
        wave.close()
        if (waveFill==null) waveFill = LinearGradient(0f,h-44*d,0f,h-4*d,
            withOpacity(p.primary,.16f),withOpacity(p.primary,0f),Shader.TileMode.CLAMP)
        brush.style = Paint.Style.FILL; brush.shader = waveFill
        canvas.drawPath(wave,brush)
        brush.shader = null
    }
    internal fun drawPlate(canvas: Canvas) {
        if (tag != "page") paintSurface(canvas)
        if (tag != null) buttons.forEachIndexed { i,b -> b.well(canvas,glass.drops[i],tag == "top") }
    }
    override fun dispatchDraw(canvas: Canvas) {
        buttons.clear()
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child is GlassButton && child.visibility == View.VISIBLE && child.width>4*d) buttons.add(child)
        }
        if (buttons.isNotEmpty()) {
            val dt = time.next()
            var moving = false
            buttons.forEachIndexed { i,b -> if (b.prepare(glass.drops[i],dt)) moving = true }
            val top = tag == "top"
            val dialogPill = tag == null
            val lifted = (top || castsShadow) && LiquidGlassShader.enabled
            if (LiquidGlassShader.enabled && (lifted || dialogPill)) {
                val p = Palette.p
                brush.style = Paint.Style.FILL
                for (i in buttons.indices) {
                    val a = glass.drops[i]
                    brush.color = withOpacity(if (dialogPill) p.card else p.ink, if (dialogPill) .04f else .045f)
                    brush.setShadowLayer(d*(3.2f+3f*a.lift),0f,d*(1.5f+a.lift),
                        withOpacity(0x0b213f,(if (dialogPill) .14f else .19f)+.12f*a.lift+p.darkness*.18f))
                    canvas.drawRoundRect(a.x-a.hw,a.y-a.hh,a.x+a.hw,a.y+a.hh,a.r,a.r,brush)
                }
                brush.clearShadowLayer()
            }
            val base = if (top) mix(Palette.p.page,Palette.p.primary,.068f) else Palette.p.card
            if (dialogPill) {
                // 弹窗内按钮（如「吸附·中」「标准」「横握」等）不绘制静态凹槽底块，避免文字后出现额外色块。
                glass.draw(canvas,width,height,Material.BUTTON,base,buttons.size,sampleOnly=true) { bg ->
                    bg.drawColor(base)
                }
            } else {
                glass.draw(canvas,width,height,Material.BUTTON,base,buttons.size,relief=lifted) { bg ->
                    buttons.forEachIndexed { i,b -> b.well(bg,glass.drops[i],top) }
                }
            }
            if (moving) postInvalidateOnAnimation()
        }
        super.dispatchDraw(canvas)
    }
}
