package com.airyoke.ui.glass

import android.content.Context
import android.graphics.*
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.*
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.airyoke.ui.*
import com.airyoke.ui.motion.*
import com.airyoke.ui.theme.*
import kotlin.math.*

internal fun Context.px(v: Int) = (resources.displayMetrics.density*v).roundToInt()
internal class Panel(context: Context) : FrameLayout(context) {
    var onHighlight: ((Boolean) -> Unit)? = null
    override fun drawableStateChanged() {
        super.drawableStateChanged()
        onHighlight?.invoke(isPressed || isHovered || isFocused)
    }
    init { clipChildren = false; clipToPadding = false }
    fun <T: View> add(child: T, x: Int, y: Int, w: Int, h: Int): T {
        addView(child,LayoutParams(context.px(w),context.px(h)).apply {
            leftMargin = context.px(x); topMargin = context.px(y)
        })
        return child
    }
    fun label(value: String, x: Int, y: Int, w: Int, h: Int, size: Float = 13f,
              muted: Boolean = false, centered: Boolean = false): CopyLabel {
        val label = CopyLabel(context,muted)
        label.text = value
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP,size)
        label.gravity = Gravity.CENTER_VERTICAL or if (centered) Gravity.CENTER_HORIZONTAL else Gravity.START
        label.typeface = Typeface.create("sans-serif-medium",if (size >= 17f) Typeface.BOLD else Typeface.NORMAL)
        label.isSingleLine = true
        label.ellipsize = android.text.TextUtils.TruncateAt.END
        return add(label,x,y,w,h)
    }
    fun pill(value: String, x: Int, y: Int, w: Int, h: Int, lit: Boolean = false, action: (GlassButton) -> Unit): GlassButton {
        val row = LiquidGlassHostLayout(context)
        val button = GlassButton(context)
        button.lit = lit; button.title = value; button.setOnClickListener { action(button) }
        row.addView(button,LinearLayout.LayoutParams(-1,-1))
        add(row,x,y,w,h)
        return button
    }
}
internal class CopyLabel(c: Context, private val muted: Boolean) : AppCompatTextView(c), Themed {
    var onAccent = false
    init { includeFontPadding = false; recolor() }
    override fun recolor() { setTextColor(if (onAccent) Palette.p.onPrimary else if (muted) Palette.p.muted else Palette.p.ink) }
}

internal fun View.roundFill(color: Int, r: Int) {
    background = GradientDrawable().apply { setColor(color); cornerRadius = context.px(r).toFloat() }
}

/** 整个弹层共用一个轮廓和原点，不重采样任何文字层。独立窗口保留主界面失焦释放逻辑。 */
internal class GlassSheet(
    private val anchor: View,
    private val designWidth: Int,
    private val designHeight: Int,
    private val menu: Boolean = false,
    private val origin: RectF? = null
) {
    companion object {
        private val openSheets = linkedSetOf<GlassSheet>()
        fun dismissFor(root: View) {
            openSheets.filter { it.owner === root.rootView }.asReversed().forEach { it.dismiss() }
        }
        private fun dismissSiblingMenus(parent: GlassSheet?) {
            openSheets.filter { it.menu && it.parentSheet === parent }.asReversed().forEach { it.dismiss() }
        }
        private fun dismissChildrenOf(sheet: GlassSheet) {
            openSheets.filter { it.parentSheet === sheet }.asReversed().forEach { it.dismiss() }
        }
    }
    // 弹出位置属于触发按钮，生命周期属于最外层的座舱窗口；同时记录父级弹层以支持快速切换与级联销毁。
    private val parentSheet: GlassSheet? = openSheets.lastOrNull { it.body.rootView === anchor.rootView }
    private val owner: View = parentSheet?.owner ?: anchor.rootView
    private val context = anchor.context
    private val d = context.resources.displayMetrics.density
    private val dialog = AppCompatDialog(context)
    val panel = Panel(context)
    private val body = Body(context)
    private val opening = Spring()
    private val wobble = Spring()
    private val time = FrameStep()
    private var closing = false
    private var onClosed: (() -> Unit)? = null
    var dismissed: () -> Unit = {}
    val showing get() = dialog.isShowing
    private val transform = Matrix()
    private val fallbackLocation = IntArray(2)
    private val anchorBounds = RectF()
    private var hasCapturedAnchor = false
    private val screen = IntArray(2)
    private val forceDismiss = Runnable {
        if (closing && dialog.isShowing) {
            body.visibility = View.INVISIBLE
            dialog.dismiss()
        }
    }

    init {
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(body)
        dialog.setCanceledOnTouchOutside(false)
        dialog.onBackPressedDispatcher.addCallback(object: OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { close() }
        })
        dialog.setOnDismissListener {
            body.removeCallbacks(forceDismiss)
            dismissChildrenOf(this@GlassSheet)
            openSheets.remove(this@GlassSheet)
            Palette.detach(body)
            if (menu) (anchor as? GlassButton)?.expanded = false
            dismissed()
            val action = onClosed
            onClosed = null
            if (anchor.isAttachedToWindow) action?.invoke()
        }
        body.addView(panel,FrameLayout.LayoutParams(context.px(designWidth),context.px(designHeight)))
        panel.isClickable = true
        panel.alpha = 0f
        panel.pivotX = 0f; panel.pivotY = 0f
        body.setOnClickListener { close() }
    }

    private fun captureAnchor() {
        if (origin != null) {
            anchorBounds.set(origin)
            hasCapturedAnchor = true
            return
        }
        if (!anchor.isAttachedToWindow || anchor.width <= 0 || anchor.height <= 0) return
        anchor.getLocationOnScreen(fallbackLocation)
        transform.reset()
        anchor.transformMatrixToGlobal(transform)
        val inset = if (anchor is GlassButton) {
            if ((anchor.parent as? View)?.tag == "top") 3f * d else 2f * d
        } else 0f
        val leftInset = min(inset, anchor.width * .25f)
        val topInset = min(inset, anchor.height * .25f)
        anchorBounds.set(leftInset, topInset, anchor.width - leftInset, anchor.height - topInset)
        transform.mapRect(anchorBounds)
        // 用全局变换的宽高 + getLocationOnScreen 校正屏幕原点，确保与可见胶囊 1:1 重合。
        val scaleX = if (anchor.width > 0) anchorBounds.width() / (anchor.width - 2f * leftInset).coerceAtLeast(1f) else 1f
        val scaleY = if (anchor.height > 0) anchorBounds.height() / (anchor.height - 2f * topInset).coerceAtLeast(1f) else 1f
        anchorBounds.offsetTo(
            fallbackLocation[0].toFloat() + leftInset * scaleX,
            fallbackLocation[1].toFloat() + topInset * scaleY,
        )
        hasCapturedAnchor = true
    }

    fun show() {
        if (menu) dismissSiblingMenus(parentSheet)
        captureAnchor()
        val window = requireNotNull(dialog.window)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setWindowAnimations(0)
        WindowCompat.setDecorFitsSystemWindows(window,false)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            gravity = Gravity.CENTER
        }
        opening.snap(0f)
        opening.target = 1f
        wobble.snap(0f)
        wobble.velocity = if (menu) 0f else 2.4f
        panel.alpha = 0f
        body.visibility = View.VISIBLE
        Palette.attach(body)
        if (menu) (anchor as? GlassButton)?.expanded = true
        dialog.show()
        openSheets.add(this)
        window.setLayout(-1,-1)
        WindowCompat.getInsetsController(window,window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    fun close(action: (() -> Unit)? = null) {
        if (closing) return
        closing = true; onClosed = action
        dismissChildrenOf(this)
        if (menu) (anchor as? GlassButton)?.expanded = false
        if (!dialog.isShowing || body.width <= 0 || panel.width <= 0 || opening.x <= .015f) {
            body.visibility = View.INVISIBLE
            panel.alpha = 0f
            if (dialog.isShowing) dialog.dismiss()
            return
        }
        opening.target = 0f; opening.velocity = min(0f,opening.velocity)
        wobble.velocity = if (menu) 0f else -1.4f
        body.removeCallbacks(forceDismiss)
        body.postDelayed(forceDismiss, 480)
        body.invalidate()
    }
    fun dismiss() {
        closing = true
        onClosed = null
        body.removeCallbacks(forceDismiss)
        dismissChildrenOf(this)
        if (dialog.isShowing) dialog.dismiss()
    }

    private inner class Body(c: Context) : FrameLayout(c) {
        private val glass = LiquidGlassShader(d)
        private val clip = Path()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sourceLocation = IntArray(2)
        private val currentRect = RectF()
        private var settled = false
        init { setWillNotDraw(false); clipChildren = false; clipToPadding = false; isClickable = true }
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (closing) return true
            if (opening.x < .74f) {
                // 展开中段点菜单外部可立即收回，点内部则待到位再响应，绝不吞掉外部关闭。
                if (e.actionMasked == MotionEvent.ACTION_DOWN && !currentRect.isEmpty && !currentRect.contains(e.x, e.y)) {
                    close()
                }
                return true
            }
            return false
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (closing) return true
            if (opening.x < .74f) {
                if (event.actionMasked == MotionEvent.ACTION_DOWN && !currentRect.isEmpty && !currentRect.contains(event.x, event.y)) {
                    close()
                    performClick()
                }
                return true
            }
            return super.onTouchEvent(event)
        }
        override fun performClick(): Boolean = super.performClick()
        override fun onDraw(canvas: Canvas) {
            val dt = time.next()
            val t = if (closing) opening.step(dt,if (menu) 340f else 310f,.94f,true)
                else opening.step(dt,if (menu) 215f else 185f,if (menu) .62f else .56f)
            val wiggle = if (menu) 0f else wobble.step(dt,260f,.42f)
            if (closing && t <= .015f) {
                panel.alpha = 0f
                clip.rewind()
                currentRect.setEmpty()
                visibility = INVISIBLE
                removeCallbacks(forceDismiss)
                post { if (dialog.isShowing) dialog.dismiss() }
                return
            }
            if (opening.moving || (!menu && wobble.moving)) postInvalidateOnAnimation()
            if (panel.width<=0 || panel.height<=0) return
            getLocationOnScreen(screen)
            if (!closing || !hasCapturedAnchor) captureAnchor()
            if (!hasCapturedAnchor) return

            val ax = anchorBounds.left - screen[0]
            val ay = anchorBounds.top - screen[1]
            val aw = anchorBounds.width().coerceAtLeast(1f)
            val ah = anchorBounds.height().coerceAtLeast(1f)

            val rawInsets = rootWindowInsets
            val safe = if (rawInsets != null) {
                val cutout = rawInsets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout())
                val tappable = rawInsets.getInsets(WindowInsets.Type.tappableElement())
                val status = rawInsets.getInsets(WindowInsets.Type.statusBars())
                CockpitSafeInsets.compute(
                    cutout.left, cutout.top, cutout.right, cutout.bottom,
                    tappable.left, tappable.top, tappable.right, tappable.bottom,
                    status.top, false,
                )
            } else SafePadding.ZERO

            val frame = SheetMorphGeometry.evaluate(
                t = t,
                wiggle = wiggle,
                closing = closing,
                menu = menu,
                density = d,
                ax = ax,
                ay = ay,
                aw = aw,
                ah = ah,
                safeLeft = safe.left.toFloat(),
                safeTop = safe.top.toFloat(),
                safeRight = (width - safe.right).toFloat(),
                safeBottom = (height - safe.bottom).toFloat(),
                panelWidth = panel.width.toFloat(),
                panelHeight = panel.height.toFloat(),
            )
            if (frame.finishedClose) {
                panel.alpha = 0f
                clip.rewind()
                currentRect.setEmpty()
                visibility = INVISIBLE
                removeCallbacks(forceDismiss)
                post { if (dialog.isShowing) dialog.dismiss() }
                return
            }

            val x = frame.x; val y = frame.y; val w = frame.w; val h = frame.h; val r = frame.r
            settled = !closing && t >= .995f && abs(wiggle) < .005f
            currentRect.set(x, y, x + w, y + h)
            panel.translationX = x; panel.translationY = y
            panel.scaleX = w / panel.width; panel.scaleY = h / panel.height
            panel.alpha = frame.contentAlpha
            if (panel.tag != frame.innerStrength) {
                panel.tag = frame.innerStrength
                invalidateLenses(panel)
            }

            val f = t.coerceIn(0f, 1f)
            if (!menu) canvas.drawColor(alpha(0x101621, .20f * f * frame.shellAlpha))
            clip.rewind()
            if (frame.shellAlpha <= .01f) return
            clip.addRoundRect(x, y, x + w, y + h, r, r, Path.Direction.CW)
            paint.color = alpha(0x101621, .14f * f * frame.shellAlpha)
            canvas.drawRoundRect(x, y + 3 * d, x + w, y + h + 3 * d, r, r, paint)
            canvas.save()
            canvas.translate(x, y)
            glass.first.place(w * .5f, h * .5f, w * .5f, h * .5f, r)
            glass.draw(
                canvas,
                ceil(w).toInt(),
                ceil(h).toInt(),
                if (menu) Material.MENU else Material.SHEET,
                if (menu) Palette.p.card else Palette.p.page,
                strength = frame.shellAlpha,
                sampleOnly = true,
            ) { c2 ->
                c2.drawColor(Palette.p.page)
                c2.translate(-x, -y)
                val root = anchor.rootView.findViewById<View>(android.R.id.content)
                if (root != null) drawScene(root, c2)
            }
            canvas.restore()
        }
        private fun invalidateLenses(view: View) {
            view.invalidate()
            if (view is ViewGroup) for (i in 0 until view.childCount) invalidateLenses(view.getChildAt(i))
        }
        // 仅复用座舱背景、仪表和导轨，面板下绝不出现旧文字或上一次玻璃。
        private fun drawScene(view: View, c2: Canvas) {
            if (view.visibility != VISIBLE) return
            if (view is LiquidGlassHostLayout || view is AttitudeIndicatorView || view is AxisSliderView) {
                view.getLocationOnScreen(sourceLocation)
                c2.save()
                c2.translate((sourceLocation[0]-screen[0]).toFloat(),(sourceLocation[1]-screen[1]).toFloat())
                when (view) {
                    is LiquidGlassHostLayout -> view.drawPlate(c2)
                    is AxisSliderView -> view.drawPlate(c2)
                    is AttitudeIndicatorView -> view.drawPlate(c2)
                }
                c2.restore()
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) drawScene(view.getChildAt(i),c2)
        }
        override fun dispatchDraw(canvas: Canvas) {
            if (clip.isEmpty || (closing && panel.alpha <= .005f)) return
            if (settled) {
                // 面板静止后解除外框裁剪，确保靠近四角的按钮按下膨胀时绝不被切出方角。
                super.dispatchDraw(canvas)
                return
            }
            canvas.save()
            canvas.clipPath(clip)
            super.dispatchDraw(canvas)
            canvas.restore()
        }
    }
}

/** 蓝牙设备、握持配置和预设共用可滚动面板，机型单独使用跟手透镜。 */
internal fun choices(anchor: View, title: String, labels: List<String>, current: Int = -1,
                     dropdown: Boolean = false, origin: RectF? = null, select: (Int) -> Unit) {
    val menu = dropdown
    val height = if (menu) 40+min(4,labels.size)*49 else min(338,72+labels.size*48)
    val sheet = GlassSheet(anchor,if (menu) 218 else 398,height,menu,origin)
    val panel = sheet.panel
    panel.label(title,20,if (menu) 4 else 10,if (menu) 180 else 284,if (menu) 24 else 40,if (menu) 12f else 17f,menu)
    if (!menu) panel.pill("取消",306,10,78,40) { sheet.close() }
    val list = LinearLayout(anchor.context).apply { orientation = LinearLayout.VERTICAL }
    val scroll = ScrollView(anchor.context).apply { addView(list); isVerticalScrollBarEnabled = false }
    panel.add(scroll,10,if (menu) 28 else 56,if (menu) 198 else 378,if (menu) height-38 else height-68)
    val p = Palette.p
    labels.forEachIndexed { index, value ->
        val item = Panel(anchor.context)
        val selected = index == current
        val w = if (menu) 198 else 378
        item.label(value,14,0,w-58,48,14f)
        if (selected) {
            val check = item.label("✓",w-36,13,22,22,14f,centered=true)
            check.roundFill(p.primary,11)
            check.onAccent = true
        }
        fun highlight(hover: Boolean) {
            item.roundFill(when {
                hover -> mix(p.card,p.primary,.19f)
                selected -> mix(p.card,p.primary,.11f)
                else -> Color.TRANSPARENT
            },17)
        }
        highlight(false)
        item.onHighlight = { highlight(it) }
        item.isFocusable = true
        item.setOnClickListener { sheet.close { select(index) } }
        list.addView(item,LinearLayout.LayoutParams(-1,anchor.context.px(if (menu) 49 else 48)))
    }
    sheet.show()
}
