package com.airyoke.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Path
import com.airyoke.ui.Palette
import com.airyoke.ui.glass.LiquidGlassShader
import com.airyoke.ui.glass.Material
import com.airyoke.ui.motion.*
import com.airyoke.ui.theme.alpha
import com.airyoke.ui.theme.mix
import kotlin.math.*
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.airyoke.core.ThrottleDrag
import com.airyoke.core.DetentSnapper
import com.airyoke.core.LeverMapping

/** 可同时触摸的长行程推杆，反推与脚舵在释放或取消时立即复位。 */
class AxisSliderView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = 0) : View(context, attrs, defStyleAttr) {
    enum class Orientation { VERTICAL, HORIZONTAL }
    var orientation = Orientation.VERTICAL
    var bipolar = false
    var reverseDetentFraction = 0f
    var autoCenter = false
    var showScale = false
    var requireDrag = false
    private val drag = ThrottleDrag(ViewConfiguration.get(context).scaledTouchSlop.toFloat())
    var reversed = false
    var releaseNegativeToZero = false
    var discrete = false
    var label = ""
        set(v) { if (field != v) { field = v; invalidate() } }
    var stops: List<Pair<Float, String>> = emptyList()
        set(v) { field = v; initialized = false; invalidate() }
    var travelMap: List<Pair<Float, Float>> = emptyList()
    val snapper = DetentSnapper()
    var value = 0f
        set(v) { if (field != v) { field = if (v.isFinite()) v.coerceIn(-1f,1f) else 0f; invalidate() } }
    /** 仅油门启用：value 保留触控目标，主滑块单独显示模拟器反馈。 */
    var percentLevers = false
    var feedbackMode = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var feedbackValue: Float? = null
        set(v) { if (field != v) { field = v?.takeIf { it.isFinite() }?.coerceIn(-1f,1f); invalidate() } }
    var feedbackValue2: Float? = null
        set(v) { if (field != v) { field = v?.takeIf { it.isFinite() }?.coerceIn(-1f,1f); invalidate() } }
    var feedbackFresh = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var showTarget = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var onValueChanged: ((Float) -> Unit)? = null
    var onReleased: (() -> Unit)? = null
    var isEngaged = false
        private set
    private var pointerId = -1
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private val start get() = if (orientation == Orientation.VERTICAL) dp(if (feedbackMode) 83f else 70f) else minOf(dp(35f),width*.23f)
    private val end get() = if (orientation == Orientation.VERTICAL) height - dp(24f) else width - start
    private val zero get() = if (bipolar) 0.5f else reverseDetentFraction.coerceIn(0f, .45f)
    internal fun fraction(v: Float): Float {
        val f = if (travelMap.isNotEmpty()) LeverMapping.interpolate(v, travelMap)
            else if (v >= 0) zero + v * (1 - zero) else zero + v * zero
        return if (reversed) 1 - f else f
    }
    private fun fromFraction(f: Float): Float {
        val p = if (reversed) 1 - f else f
        if (travelMap.isNotEmpty()) return LeverMapping.interpolate(p, travelMap.map { it.second to it.first })
        return if (p >= zero) (p - zero) / (1 - zero) else if (zero > 0) (p - zero) / zero else 0f
    }
    fun setValueSilently(v: Float) { value = v }
    fun release(notify: Boolean = true) {
        drag.reset()
        rawTouchFrac = null
        val wasEngaged = isEngaged
        isEngaged = false
        if (autoCenter || (releaseNegativeToZero && value < 0 && wasEngaged)) {
            value = 0f
            if (notify) onValueChanged?.invoke(value)
        }
        pointerId = -1
        snapper.reset()
        if (notify) onReleased?.invoke()
        invalidate()
    }
    private val glass = LiquidGlassShader(density,2)
    private var slotShader: Shader? = null
    private var slotColor = 0
    private var slotWidth = 0
    private val physics = LiquidSliderPhysics()
    private val bounce = Spring()
    private val frame = FrameStep()
    private var hydraulic = 0f
    private var initialized = false
    private var rawTouchFrac: Float? = null
    private val wing = Path()
    private val marks = listOf(0f to "收",.5f to "½",1f to "全")
    private val medium = Typeface.create("sans-serif-medium",Typeface.NORMAL)
    private val bold = Typeface.create("sans-serif",Typeface.BOLD)

    private fun text(c: Canvas, str: String, x: Float, y: Float, size: Float, color: Int, available: Float,
                     centered: Boolean = false, heavy: Boolean = false) {
        paint.style = Paint.Style.FILL
        paint.color = color
        paint.typeface = if (heavy) bold else medium
        paint.textAlign = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
        paint.textSize = dp(size)
        val w = paint.measureText(str)
        if (w>available && w>0f) paint.textSize *= available.coerceAtLeast(1f)/w
        c.drawText(str,x,y-(paint.ascent()+paint.descent())*.5f,paint)
    }
    private fun pos(v: Float) = if (orientation == Orientation.VERTICAL)
        end-fraction(v)*(end-start) else start+fraction(v)*(end-start)

    private fun drawWing(c: Canvas, f: Float, x: Float, y: Float, w: Float) {
        c.save()
        c.translate(x,y)
        c.scale(w/44f,w/44f)
        paint.color = Palette.p.muted
        wing.rewind()
        wing.moveTo(1f,0f)
        wing.cubicTo(1f,-6f,12f,-6f,28f,-1f)
        wing.lineTo(27f,2f)
        wing.quadTo(3f,4f,1f,0f)
        c.drawPath(wing,paint)
        c.translate(29+2*f,1+f)
        c.rotate(f*40)
        paint.color = Palette.p.primary
        wing.rewind(); wing.moveTo(0f,-1.7f); wing.lineTo(13f,1.3f); wing.lineTo(0f,2f); wing.close()
        c.drawPath(wing,paint)
        c.restore()
    }
    internal fun drawPlate(canvas: Canvas) {
        if (end<=start) return
        val vertical = orientation == Orientation.VERTICAL
        val mid = if (vertical) width*.30f else height*.62f
        val rail = if (vertical) minOf(dp(12f),width*.12f) else dp(10f)
        paint.color = Palette.p.inset; paint.style = Paint.Style.FILL
        if (vertical) rect.set(mid-rail,start-rail,mid+rail,end+rail)
        else rect.set(start-rail,mid-rail,end+rail,mid+rail)
        canvas.drawRoundRect(rect,rail,rail,paint)
        val v = if (feedbackMode) feedbackValue ?: return else value
        paint.color = Palette.p.primary; paint.strokeWidth = dp(6f)
        if (vertical) canvas.drawLine(mid,pos(0f),mid,pos(v),paint)
        else canvas.drawLine(pos(0f),mid,pos(v),mid,paint)
    }
    override fun onDraw(canvas: Canvas) {
        if (end<=start || width<=0 || height<=0) return
        val p = Palette.p
        val vertical = orientation == Orientation.VERTICAL
        val displayed = if (feedbackMode) feedbackValue else if (discrete && !isEnabled) null else value
        val dual = feedbackMode && vertical
        val goal = displayed ?: 0f
        val dt = frame.next()
        val goalFrac = fraction(goal)
        if (!initialized || displayed == null) {
            physics.snap(goalFrac); hydraulic = goal
            initialized = displayed != null
        }
        // 飞控数值已经在触摸回调中更新，弹簧与端点橡皮筋只改变画面坐标。
        if (physics.target != goalFrac && discrete) bounce.velocity = 5f
        physics.target = goalFrac
        physics.dragging = isEngaged && !feedbackMode
        if (physics.dragging) {
            val raw = rawTouchFrac
            if (raw != null && !discrete) {
                physics.setFingerRaw(raw, 0f, 1f)
            } else {
                physics.setFingerRaw(goalFrac, 0f, 1f)
            }
        }
        val spanDp = (end - start) / density
        val (relK, relR) = when {
            autoCenter && !isEngaged -> 205f to .48f
            discrete -> 295f to .56f
            else -> 240.25f to .79f
        }
        val visFrac = physics.step(
            seconds = dt,
            spanDp = spanDp,
            releaseStiffness = relK,
            releaseRatio = relR,
            keepLift = (discrete || autoCenter) && physics.moving,
        )
        hydraulic += (goal-hydraulic)*(1f-exp(-dt/.23f))
        if (abs(hydraulic-goal)<.001f) hydraulic = goal
        val pop = bounce.step(dt,295f,.56f)
        if (physics.moving || bounce.moving || discrete && hydraulic!=goal) postInvalidateOnAnimation()

        val w = width.toFloat()
        val h = height.toFloat()
        val mid = if (vertical) w*.30f else h*.62f
        val rail = if (vertical) minOf(dp(12f),w*.12f) else dp(10f)
        val maxHalf = if (vertical) minOf(w*.245f,dp(if (requireDrag) 27f else 24f)) else minOf(dp(26f),w*.16f)
        val def = physics.deform(maxHalf, dp(16.5f), vertical = vertical)
        val raised = def.lift.coerceIn(0f, 1f)
        val hw = def.hw
        val hh = def.hh
        val at = if (vertical) end - visFrac * (end - start) else start + visFrac * (end - start)
        val fillAt = if (vertical) end - visFrac.coerceIn(0f, 1f) * (end - start) else start + visFrac.coerceIn(0f, 1f) * (end - start)
        val current = pos(hydraulic)
        val baseline = pos(0f)
        val color = when {
            !isEnabled && !requireDrag || dual && !feedbackFresh -> p.muted
            goal < 0 && vertical -> p.amber
            else -> p.primary
        }
        val second = feedbackValue2
        val count = if (displayed==null) 0 else if (dual && second!=null) 2 else 1
        val split = count==2
        glass.first.place(if (vertical) mid-(if (split) hw*.5f else 0f) else at,
            if (vertical) at else mid, if (split) hw*.47f else hw,hh,hh,color,0f,raised)
        if (split) glass.drops[1].place(mid+hw*.5f,pos(second!!),hw*.47f,hh,hh,color,.24f,raised)
        val labels = if (stops.isNotEmpty()) stops else if (showScale) marks else emptyList()
        val tickX = mid+maxHalf+dp(1f)
        val labelX = maxOf(tickX+dp(8f),mid+hw+minOf(dp(10f),w*.09f))
        val step = scaleStep(labels.size,end-start,dp(17f))
        glass.draw(canvas,width,height,if (vertical) Material.LENS else Material.ROLLER,p.card,count) { c ->
            paint.style = Paint.Style.FILL
            paint.color = p.inset
            if (vertical) rect.set(mid-rail,start-rail,mid+rail,end+rail)
            else rect.set(start-rail,mid-rail,end+rail,mid+rail)
            if (vertical) {
                if (slotShader==null || slotColor!=p.inset || slotWidth!=width) {
                    slotColor=p.inset; slotWidth=width
                    slotShader = LinearGradient(mid-rail,0f,mid+rail,0f,
                        intArrayOf(mix(p.inset,p.ink,.10f),p.inset,mix(p.inset,p.card,.44f)),
                        floatArrayOf(0f,.23f,1f),Shader.TileMode.CLAMP)
                }
                paint.shader = slotShader
            }
            c.drawRoundRect(rect,rail,rail,paint)
            paint.shader = null
            paint.strokeCap = Paint.Cap.ROUND
            if (vertical) {
                val n = ((end-start)/dp(7f)).roundToInt().coerceAtLeast(1)
                paint.strokeWidth = dp(1f)
                for (i in 0..n) {
                    val y = start+(end-start)*i/n
                    val major = i%5==0
                    val half = rail*(if (major) .50f else .29f)
                    paint.color = alpha(p.muted,if (major) .26f else .14f)
                    c.drawLine(mid-half,y,mid+half,y,paint)
                }
            }
            paint.strokeWidth = dp(6f)
            if (displayed != null) {
                if (discrete) {
                    paint.color = mix(p.card,p.primary,.28f)
                    c.drawLine(mid,baseline,mid,pos(goal),paint)
                }
                paint.color = color
                if (vertical) c.drawLine(mid,baseline,mid,if (discrete) current else fillAt,paint)
                else c.drawLine(baseline,mid,fillAt,mid,paint)
            }
            if (!vertical) {
                paint.strokeWidth = dp(1.5f)
                paint.color = alpha(p.muted,.48f)
                for (i in 0..12) {
                    val x = start+i*(end-start)/12
                    val len = dp(if (i==6) 8f else if (i%3==0) 5f else 2f)
                    c.drawLine(x,mid-len,x,mid+len,paint)
                }
            } else {
                for (i in labels.indices) {
                    val y = pos(labels[i].first)
                    val pulse = (1f-abs(at-y)/dp(26f)).coerceIn(0f,1f)
                    paint.strokeWidth = dp(1.4f)
                    paint.color = mix(p.inset,color,pulse*.8f)
                    c.drawLine(tickX-dp(2f+5*pulse),y,tickX+dp(4f),y,paint)
                }
            }
        }
        for (i in 0 until count) {
            val a = glass.drops[i]
            val fg = if (LiquidGlassShader.enabled) color else p.onPrimary
            if (split) {
                text(canvas,if (i==0) "1" else "2",a.x,a.y,11f,p.ink,a.hw*1.6f,true,true)
            } else if (vertical) {
                paint.color = fg; paint.strokeWidth = dp(2.2f)
                canvas.drawLine(mid-hw*.47f,at,mid+hw*.47f,at,paint)
            } else {
                val angle = (at-baseline)/dp(13.5f)
                for (j in 0..15) {
                    val phase = angle+j*PI.toFloat()/8
                    val light = cos(phase)
                    if (light <= 0f) continue
                    val x = at+sin(phase)*hw*.80f
                    paint.color = alpha(fg,.14f+.42f*light); paint.strokeWidth = dp(1.2f)
                    canvas.drawLine(x,mid-hh*.48f,x,mid+hh*.48f,paint)
                }
                paint.color = fg; paint.strokeWidth = dp(2.6f)
                canvas.drawLine(at,mid-hh*.57f,at,mid+hh*.57f,paint)
            }
        }
        val caption = displayed?.let { displayCaption(it) } ?: "—"
        val status = when {
            !dual -> ""
            displayed == null -> "等待回读"
            !feedbackFresh -> "反馈过期"
            showTarget -> "目标 " + displayCaption(value)
            else -> "双杆回读"
        }
        if (vertical) {
            val margin = minOf(dp(15f),w*.13f)
            val limit = w-2*margin
            text(canvas,if (dual) "油门" else if (discrete) "襟翼" else label,margin,dp(17f),12.5f,p.muted,limit,heavy=true)
            if (discrete) {
                if (displayed!=null) text(canvas,caption,w-margin-dp(6f),dp(17f),18f*(1+pop),p.primary,w*.21f,true,true)
                drawWing(canvas,hydraulic,margin,dp(38f),limit*.51f)
                text(canvas,if (displayed==null) "—" else "≈${(hydraulic*40).roundToInt()}°",
                    margin+limit*.53f,dp(40f),12f,p.muted,limit*.50f)
            } else if (dual) {
                val secondText = second?.let { displayCaption(it) } ?: "—"
                text(canvas,"① $caption  ② $secondText",margin,dp(36f),14f,p.ink,limit,heavy=true)
                text(canvas,status,margin,dp(53f),10f,if (!feedbackFresh || showTarget) p.amber else p.muted,limit)
                if (showTarget && (displayed==null || abs(value-displayed)>.006f)) {
                    paint.color = p.amber; paint.strokeWidth = dp(2.5f)
                    canvas.drawLine(mid-maxHalf,pos(value),mid+maxHalf,pos(value),paint)
                }
            } else {
                text(canvas,caption,margin,dp(40f),19f,if (goal<0) p.amber else p.ink,limit,heavy=true)
            }
            for (i in labels.indices) {
                if (!visibleScale(i,labels.lastIndex,step)) continue
                val (v,str) = labels[i]
                val y = pos(v)
                val near = (1f-abs(at-y)/dp(21f)).coerceIn(0f,1f)
                val selected = displayed!=null && (!dual || feedbackFresh) && abs(goal-v)<.006f
                text(canvas,str,labelX,y,12f+2f*near,if (selected) color else p.muted,w-labelX-dp(2f),heavy=selected)
            }
            if (isEngaged) {
                val badgeY = if (at-start>dp(46f)) at-dp(37f) else at+dp(37f)
                val bw = minOf(mid-dp(1f),dp(28f))
                paint.color = color
                canvas.drawRoundRect(mid-bw,badgeY-dp(10f),mid+bw,badgeY+dp(10f),dp(10f),dp(10f),paint)
                text(canvas,displayCaption(value),mid,badgeY,11f,p.onPrimary,bw*1.72f,true,true)
            }
        } else {
            text(canvas,if (isEngaged) (if (value>0) "+" else "")+caption else label,
                w*.5f,dp(12f),11f,if (isEngaged) color else p.muted,w*.8f,true,true)
        }
        val description = if (dual) "油门，杆位一 $caption，杆位二 ${second?.let { displayCaption(it) } ?: "—"}，$status"
            else "$label $caption"
        if (contentDescription != description) contentDescription = description
    }
    private fun displayCaption(v: Float): String = stops.firstOrNull { abs(v - it.first) < .006f }?.second
        ?: if (feedbackMode && !percentLevers) String.format(java.util.Locale.ROOT, "%.1f°", v * if (v < 0) 20f else 45f)
        else if (v < 0 && !bipolar) "反推" else "${(v * 100).roundToInt()}%"
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled && event.actionMasked != MotionEvent.ACTION_CANCEL) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointerId = event.getPointerId(0)
                isEngaged = !requireDrag
                snapper.reset()
                parent?.requestDisallowInterceptTouchEvent(true)
                if (requireDrag) drag.begin(event.y) else update(event, 0)
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointerId)
                if (index >= 0 && (!requireDrag || drag.move(event.getY(index)))) {
                    isEngaged = true
                    update(event, index)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) == pointerId) {
                if (discrete) update(event, event.actionIndex)
                release()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // 快速收襟翼时，最后一个档位可能只出现在抬手事件中。取消手势不能提交新位置。
                if (discrete && event.actionMasked == MotionEvent.ACTION_UP && event.getPointerId(0) == pointerId)
                    update(event, 0)
                release()
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
        }
        return true
    }
    private fun update(event: MotionEvent, index: Int) {
        if (!isEngaged || end <= start) return
        val unclamped = if (orientation == Orientation.VERTICAL) (end - event.getY(index)) / (end - start)
            else (event.getX(index) - start) / (end - start)
        rawTouchFrac = unclamped
        applyPosition(unclamped.coerceIn(0f, 1f), event.actionMasked == MotionEvent.ACTION_DOWN)
    }

    /** 与原生滑轨共用拖动门槛、卡位和反馈。像素坐标只用于判断是否开始拖动。 */
    internal fun canvasTouch(action: Int, position: Float, yPixels: Float) {
        if (action == MotionEvent.ACTION_CANCEL || !isEnabled) {
            release()
            return
        }
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                snapper.reset()
                isEngaged = !requireDrag
                if (requireDrag) drag.begin(yPixels) else applyPosition(position, true)
            }
            MotionEvent.ACTION_MOVE -> if (!requireDrag || drag.move(yPixels)) {
                if (requireDrag) isEngaged = true
                if (isEngaged) applyPosition(position, false)
            }
            MotionEvent.ACTION_UP -> {
                if (isEngaged && discrete) applyPosition(position, false)
                release()
            }
        }
    }

    private fun applyPosition(raw: Float, down: Boolean) {
        invalidate()
        val previous = value
        val points = stops.map { fraction(it.first) }
        val snapped = if (discrete) points.minByOrNull { abs(it - raw) } ?: raw else snapper.apply(raw, points)
        value = fromFraction(snapped)
        if (stops.any { abs(value - it.first) < .001f } && abs(previous - value) > .001f)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        if (!discrete || down || abs(previous - value) > .001f)
            onValueChanged?.invoke(value)
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun onDetachedFromWindow() { release(); super.onDetachedFromWindow() }
}
