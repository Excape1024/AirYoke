package com.airyoke.ui.glass

import android.content.Context
import android.graphics.*
import android.view.*
import android.widget.SeekBar
import androidx.appcompat.widget.AppCompatCheckBox
import androidx.appcompat.widget.AppCompatSeekBar
import com.airyoke.ui.Palette
import com.airyoke.ui.motion.*
import com.airyoke.ui.theme.*
import kotlin.math.*

private fun View.innerStrength(): Float {
    var v = parent
    while (v is View) {
        (v.tag as? Float)?.let { return it }
        v = v.parent
    }
    return 1f
}

internal class Segments(c: Context, private val labels: List<String>, initial: Int,
                        private val commit: (Int) -> Unit) : View(c) {
    private val d = resources.displayMetrics.density
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    private val lens = LiquidGlassShader(d)
    private val spring = Spring(initial.toFloat())
    private val lift = Spring()
    private val shape = JellyShape()
    private val time = FrameStep()
    private var choice = initial
    private var tapping = false
    init {
        isClickable = true; isFocusable = true
        contentDescription = labels.joinToString("，")
        stateDescription = labels[choice]
    }
    fun select(i: Int) {
        choice = i; stateDescription = labels[i]; spring.target = i.toFloat(); invalidate()
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        val span = (width-8*d).coerceAtLeast(1f)
        val raw = (event.x-4*d)/span*labels.size-.5f
        val index = raw.coerceIn(0f,labels.lastIndex.toFloat())
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent.requestDisallowInterceptTouchEvent(true)
                isPressed = true
                // 拖动至两端外缘时提供与画布一致的轻微橡皮筋过冲，提交索引仍严格夹紧在有效项内。
                spring.target = raw.coerceIn(-.14f,labels.lastIndex+.14f)
                lift.target = 1f
            }
            MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL -> {
                parent.requestDisallowInterceptTouchEvent(false)
                isPressed = false
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    select(index.roundToInt()); tapping = true; performClick(); tapping = false
                } else select(choice)
            }
        }
        invalidate()
        return true
    }
    override fun performClick(): Boolean {
        if (!tapping) select((choice+1)%labels.size)
        commit(choice)
        super.performClick()
        return true
    }
    override fun onDraw(canvas: Canvas) {
        val p = Palette.p
        val dt = time.next()
        val w = width.toFloat()
        val cy = height*.5f
        val hh = cy-8*d
        val cell = ((w-8*d)/labels.size).coerceAtLeast(1f)
        val at = if (isPressed) spring.step(dt,1580f,.78f) else spring.step(dt,240.25f,.79f)
        lift.target = if (isPressed || abs(spring.target-at) > .22f) 1f else 0f
        val f = lift.step(dt,600f,.898f).coerceIn(0f,1.2f)
        val stretch = shape.step(dt,spring.velocity*cell/d)
        val clampedLift = f.coerceIn(0f,1f)
        val baseH = (hh*2-8*d).coerceAtLeast(4*d)
        val sW = (cell+24*d*f)*stretch
        val sH = (baseH+16*d*f)/stretch.pow(1.07f)
        val hw = sW*.5f
        val r = sH*.5f
        val cx = (4*d+cell*(at+.5f)).coerceIn(hw-6*d,max(hw-6*d,w+6*d-hw))
        brush.textSize = min(13.5f*d,cell/3.5f)
        fun track(c2: Canvas) {
            brush.color = mix(p.card,p.ink,.065f+.035f*p.darkness)
            c2.drawRoundRect(0f,cy-hh,w,cy+hh,hh,hh,brush)
            if (clampedLift < 1f || !LiquidGlassShader.enabled) {
                brush.color = if (!LiquidGlassShader.enabled) p.primary else alpha(p.primary,1f-clampedLift)
                c2.drawRoundRect(cx-hw,cy-r,cx+hw,cy+r,r,r,brush)
            }
        }
        fun labels(c2: Canvas, behind: Boolean) {
            labels.forEachIndexed { i,str ->
                val selected = (1-abs(i-at)).coerceIn(0f,1f)
                brush.color = if (behind) p.ink else mix(p.muted,p.onPrimary,selected)
                c2.drawText(str,4*d+cell*(i+.5f),cy-(brush.ascent()+brush.descent())*.5f,brush)
            }
        }
        track(canvas)
        labels(canvas,false)
        if (clampedLift>.01f && LiquidGlassShader.enabled) {
            lens.first.place(cx,cy,hw,r,r,pressed=clampedLift)
            lens.draw(canvas,width,height,Material.SEGMENT,p.card,strength=clampedLift*innerStrength(),sampleOnly=true) {
                track(it); labels(it,true)
            }
        }
        if (spring.moving || lift.moving || shape.moving) postInvalidateOnAnimation()
    }
}

internal class Droplet(c: Context, title: String, initial: Boolean, commit: (Boolean) -> Unit) : AppCompatCheckBox(c) {
    private val d = resources.displayMetrics.density
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lens = LiquidGlassShader(d)
    private val time = FrameStep()
    private val slide = Spring(if (initial) 1f else 0f)
    private val lift = Spring()
    private val shape = JellyShape()
    init {
        background = null; buttonDrawable = null; contentDescription = title
        isChecked = initial
        setOnCheckedChangeListener { _,v -> commit(v); invalidate() }
    }
    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }
    override fun onDraw(canvas: Canvas) {
        val p = Palette.p
        val dt = time.next()
        slide.target = if (isChecked) 1f else 0f
        val t = slide.step(dt,438f,.72f)
        val clampedT = t.coerceIn(0f,1f)
        lift.target = if (isPressed) 1f else 0f
        val f = lift.step(dt,600f,.898f).coerceIn(0f,1f)
        val stretch = shape.step(dt,slide.velocity*20f)
        val midStretch = sin(PI.toFloat()*clampedT)
        val tw = ((22f+10f*midStretch)+(14f-2f*midStretch)*f)*stretch
        val th = ((22f-2f*midStretch)+12f*f)/stretch.pow(.65f)
        val x = width*.5f; val y = height*.5f
        val cx = x+(t-.5f)*20*d
        val hw = tw*.5f*d; val r = th*.5f*d
        brush.color = mix(p.inset,p.primary,clampedT)
        canvas.drawRoundRect(x-25*d,y-15*d,x+25*d,y+15*d,15*d,15*d,brush)
        brush.color = -1
        val glassLift = max(f,midStretch*.55f)
        if (glassLift>.02f && LiquidGlassShader.enabled) {
            lens.first.place(cx,y,hw,r,r,pressed=glassLift)
            lens.draw(canvas,width,height,Material.SEGMENT,p.card,strength=glassLift*innerStrength(),sampleOnly=true) {
                brush.color = mix(p.inset,p.primary,clampedT)
                it.drawRoundRect(x-25*d,y-15*d,x+25*d,y+15*d,15*d,15*d,brush)
            }
            brush.color = alpha(-1,1f-f)
        }
        canvas.drawRoundRect(cx-hw,y-r,cx+hw,y+r,r,r,brush)
        if (slide.moving || lift.moving || shape.moving) postInvalidateOnAnimation()
    }
}

internal class GlassRange(c: Context, upper: Int, initial: Int, private val changed: (Int) -> Unit,
                          private val finish: () -> Unit = {}) : AppCompatSeekBar(c) {
    private val d = resources.displayMetrics.density
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = d*7.5f; strokeCap = Paint.Cap.ROUND }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lens = LiquidGlassShader(d)
    private val time = FrameStep()
    private val physics = LiquidSliderPhysics(if (upper > 0) initial.toFloat()/upper else 0f)
    private var initialized = false
    private fun rawFraction(rawX: Float): Float {
        val x0 = paddingLeft.toFloat(); val x1 = width-paddingRight.toFloat()
        val span = (x1-x0).coerceAtLeast(1f)
        return (rawX-x0)/span
    }
    private fun applyTouch(rawX: Float) {
        val raw = rawFraction(rawX)
        physics.setFingerRaw(raw, 0f, 1f)
        val clamped = raw.coerceIn(0f, 1f)
        val next = (clamped * max).roundToInt().coerceIn(0, max)
        physics.target = if (max > 0) next.toFloat()/max else 0f
        if (progress != next) {
            progress = next
            changed(next)
        }
    }
    init {
        background = null; thumb = null; progressDrawable = null
        min = 0; max = upper
        setPadding(c.px(19),0,c.px(19),0)
        progress = initial
        setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, value: Int, user: Boolean) {
                if (!physics.dragging) {
                    val goal = if (max > 0) value.toFloat()/max else 0f
                    if (!initialized) physics.snap(goal) else physics.target = goal
                    if (user) changed(value)
                }
                invalidate()
            }
            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {}
        })
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                physics.dragging = true
                applyTouch(event.x)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (physics.dragging) {
                    applyTouch(event.x)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val wasDragging = physics.dragging
                physics.dragging = false
                physics.target = if (max > 0) progress.toFloat()/max else 0f
                if (wasDragging) finish()
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                invalidate()
            }
        }
        return true
    }
    override fun performClick(): Boolean = super.performClick()
    override fun onDraw(canvas: Canvas) {
        val p = Palette.p
        val dt = time.next()
        val x0 = paddingLeft.toFloat(); val x1 = width-paddingRight.toFloat()
        val span = (x1-x0).coerceAtLeast(1f)
        val targetFrac = if (max > 0) progress.toFloat()/max else 0f
        if (!initialized) {
            physics.snap(targetFrac)
            initialized = true
        }
        if (!physics.dragging) physics.target = targetFrac
        val vis = physics.step(dt, span / d)
        val def = physics.deform(16f * d, 11.5f * d, vertical = false)
        val clampedF = def.lift.coerceIn(0f, 1f)
        val y = height * .5f
        val x = x0 + span * vis
        val fillX = x0 + span * vis.coerceIn(0f, 1f)
        val strength = innerStrength()
        if (LiquidGlassShader.enabled && strength > .05f) {
            shadowPaint.color = alpha(p.card, .03f * strength)
            shadowPaint.setShadowLayer(
                d * (3.5f + 2.5f * clampedF), 0f, d * (1.8f + clampedF),
                alpha(0x0b213f, (.13f + .10f * clampedF + p.darkness * .16f) * strength),
            )
            canvas.drawRoundRect(x - def.hw, y - def.hh, x + def.hw, y + def.hh, def.hh, def.hh, shadowPaint)
            shadowPaint.clearShadowLayer()
        }
        // 与 cockpit.html 滑杆完全同源：纯净透明水晶透镜（无灰底），清晰折射下方高亮轨道。
        lens.first.place(x, y, def.hw, def.hh, def.hh, p.primary, 0f, clampedF)
        lens.draw(canvas, width, height, Material.ROLLER, p.card, strength = strength) {
            brush.color = mix(p.card, p.ink, .12f + .06f * p.darkness)
            it.drawLine(x0, y, x1, y, brush)
            brush.color = p.primary
            it.drawLine(x0, y, fillX, y, brush)
        }
        if (physics.moving) postInvalidateOnAnimation()
    }
}

private class Swatch(c: Context, private val seed: Seed) : View(c) {
    private val d = resources.displayMetrics.density
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val time = FrameStep()
    private val scale = Spring(if (Palette.theme.seed == seed) 1f else 0f)
    init {
        contentDescription = seed.title
        isFocusable = true
        setOnClickListener { Palette.change(Palette.theme.copy(seed = seed)) }
    }
    override fun onDraw(canvas: Canvas) {
        val p = Palette.p
        isSelected = Palette.theme.seed == seed
        scale.target = if (isSelected) 1f else 0f
        val f = scale.step(time.next(),315f,.58f).coerceAtLeast(0f)
        val x = width*.5f; val y = 24*d
        brush.style = Paint.Style.FILL
        brush.color = mix(seed.light,seed.dark,p.darkness)
        val r = 17*d*(1+.09f*f)
        canvas.drawCircle(x,y,r,brush)
        if (f>.02f) {
            brush.style = Paint.Style.STROKE
            brush.strokeWidth = 2.2f*d
            brush.color = alpha(p.ink,f)
            canvas.drawCircle(x,y,r+4.2f*d,brush)
            brush.color = -1; brush.strokeCap = Paint.Cap.ROUND
            canvas.drawLine(x-6*f*d,y,x-1.5f*f*d,y+4.5f*f*d,brush)
            canvas.drawLine(x-1.5f*f*d,y+4.5f*f*d,x+6.5f*f*d,y-4.5f*f*d,brush)
        }
        brush.style = Paint.Style.FILL; brush.textSize = 11.5f*d
        brush.color = if (isSelected) p.ink else p.muted
        canvas.drawText(seed.title,x,y+33*d,brush)
        if (scale.moving) postInvalidateOnAnimation()
    }
}

private class GlassPreview(c: Context) : View(c) {
    private val d = resources.displayMetrics.density
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glass = LiquidGlassShader(d,2)
    private val clip = Path()
    override fun onDraw(canvas: Canvas) {
        val p = Palette.p
        val y = height*.5f
        val r = 20*d
        val f = innerStrength()
        val stripes = intArrayOf(p.primary,p.amber,p.green,p.red,p.primary,p.inset,p.primary)
        clip.rewind(); clip.addRoundRect(0f,0f,width.toFloat(),height.toFloat(),r,r,Path.Direction.CW)
        canvas.save(); canvas.clipPath(clip)
        glass.first.place(86*d,y,63*d,r,r)
        glass.drops[1].place(236*d,y,63*d,r,r,p.primary,1f)
        glass.draw(canvas,width,height,Material.BUTTON,p.page,2,f) { bg ->
            bg.drawColor(p.page)
            val sw = width/7f
            stripes.forEachIndexed { i,color ->
                brush.color = alpha(color,if (i%2==0) .82f else .52f)
                bg.drawRect(i*sw,0f,(i+1)*sw+1f,height.toFloat(),brush)
            }
            brush.strokeWidth = 2.2f*d; brush.color = alpha(-1,.65f)
            for (i in 0..10) bg.drawLine((18+28*i)*d,0f,(2+28*i)*d,height.toFloat(),brush)
        }
        brush.textSize = 13*d; brush.textAlign = Paint.Align.CENTER; brush.typeface = Typeface.DEFAULT_BOLD
        brush.color = p.ink
        brush.setShadowLayer(4*d,0f,0f,p.card)
        canvas.drawText("无色按钮",86*d,y+4.5f*d,brush)
        brush.color = Palette.optics.activeInk(p,p.primary,LiquidGlassShader.enabled)
        brush.setShadowLayer(4*d,0f,0f,if (p.darkness>.5f) 0x66000000 else 0x99ffffff.toInt())
        canvas.drawText("强调按钮",236*d,y+4.5f*d,brush)
        brush.clearShadowLayer()
        canvas.restore()
    }
}

/** 与原型的 700 × 356 面板共用坐标系。主题页的选项、文案和双胶囊预览保持独立。 */
internal fun themePage(c: Context): Panel = Panel(c).apply {
    val theme = Palette.theme
    label("主题模式",32,72,280,26,13.5f,true)
    add(Segments(c,Brightness.entries.map { it.title },theme.brightness.ordinal) {
        Palette.change(Palette.theme.copy(brightness = Brightness.entries[it]))
    },32,92,282,54)
    label("色彩风格 (ColorStyle)",32,152,282,26,13.5f,true)
    add(Segments(c,ColorStyle.entries.map { it.title },theme.style.ordinal) {
        Palette.change(Palette.theme.copy(style = ColorStyle.entries[it]))
    },32,172,282,54)
    label("主题种子色",32,231,275,26,13.5f,true)
    Seed.entries.forEachIndexed { i,seed -> add(Swatch(c,seed),33+46*i,254,46,65) }
    label("液态玻璃效果",362,104,210,28,13.5f)
    val hint = label("",362,129,308,20,11.5f,true)
    fun explain(enabled: Boolean) {
        hint.text = if (enabled) "开启晶莹高光折射与液态边缘" else "已切换至 FlClash 扁平质感"
    }
    explain(theme.glass)
    add(Droplet(c,"液态玻璃效果",theme.glass) {
        Palette.change(Palette.theme.copy(glass=it)); explain(it)
    },594,96,64,44)
    label("按钮玻璃透明度",362,165,216,28,13f,true)
    val number = label("${theme.clarity}%",589,165,67,28)
    number.gravity = Gravity.END or Gravity.CENTER_VERTICAL
    number.typeface = Typeface.MONOSPACE
    val control = GlassRange(c,100,theme.clarity,{
        number.text = "$it%"
        Palette.change(Palette.theme.copy(clarity=it),persist=false)
    },{ Palette.save() })
    control.contentDescription = "按钮玻璃透明度"
    add(control,343,180,332,40)
    add(GlassPreview(c),348,246,322,74)
}
