package com.airyoke.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Rect
import androidx.core.view.WindowInsetsCompat
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.drawable.toDrawable
import com.airyoke.databinding.ActivityMainBinding
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * 手机只加载随包分发的定稿画布，禁用文件、内容提供器和网络。
 * 原生线程直接处理多指操纵。页面只收到显示快照，不能调用安卓对象或发送操纵量。
 */
internal class CockpitSurface(
    private val activity: AppCompatActivity,
    private val b: ActivityMainBinding,
    private val brake: (Boolean) -> Unit,
    private val response: (JSONObject) -> Unit,
) {
    private val axes = mapOf("rudder" to b.rudderSlider, "throttle" to b.throttleSlider,
        "spoilers" to b.spoilerSlider, "flaps" to b.flapsSlider)
    private val buttons = mapOf("yoke" to b.yokeEngaged, "takeover" to b.throttleTakeover,
        "calibrate" to b.calibrateButton, "spoilerArm" to b.spoilerArm,
        "parking" to b.parkingBrake, "apDisc" to b.apDisconnectButton,
        "nws" to b.nwsButton, "gear" to b.gearButton, "trimPlus" to b.trimPlus, "trimMinus" to b.trimMinus)
    private data class Contact(val id: String, val at: Long, val startX: Float, val startY: Float,
                               var canceled: Boolean = false)
    private val contacts = mutableMapOf<Int, Contact>()
    private var queue = JSONArray()
    private var web: WebView? = null
    private var loaded = false
    private var drawing = false
    private var alive = true
    private var pendingSince = 0L
    private var visible = false
    private var f18 = false
    private var trim = false
    private var gate = 0
    private var active = false
    private var firstFrame = true
    private var windowColor = 0
    private val dispatch = SurfaceDispatchPolicy()
    private var lastStateJson: String? = null
    private var lastSnapshot: (() -> JSONObject)? = null
    private var targets: CockpitTouchTargets? = null
    private val holdSlop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
    private var zones: CockpitGestureZones? = null
    private var appliedZones = emptyList<GestureZone>()
    private val glassHealth = CockpitGlassHealth(
        alreadyNotifiedDegraded = { degradedNotified },
        markNotifiedDegraded = { degradedNotified = true },
    )
    private var lastLoggedDegradedReason: String? = null
    private fun targetsFor(w: Int, h: Int): CockpitTouchTargets {
        val density = activity.resources.displayMetrics.density
        val current = targets
        if (current != null && current.geometry.width == w && current.geometry.height == h &&
            current.density == density) return current
        return CockpitTouchTargets(CockpitGeometry(w, h), density).also { targets = it }
    }

    fun updateGestureInsets(insets: WindowInsetsCompat) {
        fun edges(mask: Int) = insets.getInsetsIgnoringVisibility(mask).let {
            SafePadding(it.left, it.top, it.right, it.bottom)
        }
        zones = CockpitGestureZones(edges(WindowInsetsCompat.Type.systemGestures()),
            edges(WindowInsetsCompat.Type.mandatorySystemGestures()))
    }

    private fun setExclusions(next: List<GestureZone>) {
        if (next == appliedZones) return
        appliedZones = next
        b.cockpitHost.systemGestureExclusionRects = next.map { Rect(it.left, it.top, it.right, it.bottom) }
    }

    private fun updateExclusions(state: JSONObject) {
        val edges = zones ?: return
        val host = b.cockpitHost
        if (!visible || back.isEnabled || !activity.hasWindowFocus() || host.width <= 0 || host.height <= 0) {
            setExclusions(emptyList())
            return
        }
        val map = targetsFor(host.width, host.height)
        val padding = SafePadding(host.left, host.top, b.root.width - host.right, b.root.height - host.bottom)
        // 使用与画面相同的手柄值和机型卡位映射，尤其是 F18 首次拖动前的回读。
        fun handle(axis: AxisSliderView, key: String): Float? =
            if (!axis.isEnabled) null else axis.fraction(state.getDouble(key).toFloat())
        setExclusions(edges.forRails(map.geometry, map.density, padding,
            handle(b.throttleSlider, "throttle"), handle(b.flapsSlider, "flaps"), b.rudderSlider.isEnabled, f18))
    }

    companion object {
        private val HOLD_BUTTONS = setOf("nws", "gear", "settings")
        // 同一进程内最多温和提示一次降级或回退，避免 Activity 重建或连续帧触发循环弹窗。
        @Volatile private var degradedNotified = false
        @Volatile private var fallbackNotified = false
    }
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            release()
            enqueue("back")
            flushUrgent()
        }
    }
    private val timeout = Runnable { if (alive && firstFrame) fallback("画布未能启动") }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    fun start() {
        activity.onBackPressedDispatcher.addCallback(activity,back)
        try {
            val page = activity.assets.open("cockpit.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val view = WebView(activity)
            web = view
            view.setBackgroundColor(Color.rgb(241,242,246))
            view.settings.apply {
                allowFileAccess = false
                allowContentAccess = false
                blockNetworkLoads = true
                javaScriptEnabled = true
                setSupportZoom(false)
                textZoom = 100
            }
            view.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                    val level = msg.messageLevel()
                    val text = "WebView[${level}]: ${msg.message()} (${msg.lineNumber()})"
                    when (level) {
                        ConsoleMessage.MessageLevel.ERROR -> Log.e("AirYoke", text)
                        ConsoleMessage.MessageLevel.WARNING -> Log.w("AirYoke", text)
                        else -> Log.d("AirYoke", text)
                    }
                    return true
                }
            }
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest) = true
                override fun onPageFinished(v: WebView, url: String) {
                    loaded = true
                    flushUrgent()
                }
                override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                    fallback("系统渲染进程已退出")
                    return true
                }
            }
            b.cockpitHost.addOnLayoutChangeListener { _, l, t, r, bottom, oldL, oldT, oldR, oldBottom ->
                // 真实窗口发生变化时，旧的按压不能套用到新坐标系。
                if (l != oldL || t != oldT || r != oldR || bottom != oldBottom) {
                    if (contacts.isNotEmpty()) release()
                    setExclusions(emptyList())
                }
            }
            view.setOnTouchListener { _, e ->
                if (active && visible && view.width > 0 && view.height > 0) {
                    touch(e, targetsFor(view.width, view.height))
                }
                true
            }
            b.cockpitHost.addView(view, -1, -1)
            view.loadDataWithBaseURL(null,page,"text/html","UTF-8",null)
            b.root.postDelayed(timeout,10000)
        } catch (e: java.io.IOException) {
            fallback("无法读取随包画布",e)
        } catch (e: RuntimeException) {
            fallback("系统网页内核不可用",e)
        }
    }

    private fun fallback(reason: String, cause: Throwable? = null) {
        if (!alive) return
        Log.e("AirYoke",reason,cause)
        close()
        b.cockpitHost.visibility = View.GONE
        b.nativeControls.visibility = View.VISIBLE
        if (!fallbackNotified) {
            fallbackNotified = true
            Toast.makeText(activity,"$reason，已启用备用操纵界面",Toast.LENGTH_LONG).show()
        }
    }

    fun close() {
        if (!alive) return
        release()
        alive = false
        setExclusions(emptyList())
        lastSnapshot = null
        lastStateJson = null
        dispatch.reset()
        b.root.removeCallbacks(timeout)
        back.remove()
        web?.let { b.cockpitHost.removeView(it); it.destroy() }
        web = null
    }

    fun resume() {
        if (!alive) return
        active = true
        pendingSince = android.os.SystemClock.uptimeMillis()
        web?.onResume()
        if (firstFrame) {
            b.root.removeCallbacks(timeout)
            b.root.postDelayed(timeout,10000)
        }
    }

    fun pause() {
        if (!alive) return
        active = false
        setExclusions(emptyList())
        visible = false
        release()
        queue = JSONArray()
        enqueue("reset")
        gate++
        back.isEnabled = false
        lastStateJson = null
        lastSnapshot = null
        dispatch.reset()
        glassHealth.reset()
        b.root.removeCallbacks(timeout)
        web?.onPause()
    }

    /** 单批在途。即使图形进程变慢，也不向它堆积飞行数据，更不阻塞操纵线程。 */
    fun render(isF18: Boolean, hasTrim: Boolean, snapshot: () -> JSONObject) {
        lastSnapshot = snapshot
        dispatchFrame(isF18, hasTrim, snapshot)
    }

    private fun flushUrgent() {
        if (!alive || !active || !loaded) return
        if (!dispatch.requestImmediateFlush(drawing)) return
        val provider = lastSnapshot ?: return
        dispatchFrame(f18, trim, provider)
    }

    private fun dispatchFrame(isF18: Boolean, hasTrim: Boolean, snapshot: () -> JSONObject) {
        val v = web ?: return
        if (!active || !loaded) return
        if (windowColor != Palette.p.page) {
            windowColor = Palette.p.page
            activity.window.setBackgroundDrawable(windowColor.toDrawable())
        }
        val now = android.os.SystemClock.uptimeMillis()
        if (drawing) {
            if (now - pendingSince > 3000) fallback("画布响应超时")
            return
        }
        var layoutChanged = false
        if (isF18 != f18 || hasTrim != trim) {
            release()
            f18 = isF18
            trim = hasTrim
            layoutChanged = true
        }
        val hasEvents = queue.length() > 0
        val state = snapshot()
        updateExclusions(state)
        val stateJson = state.toString()
        val stateChanged = layoutChanged || stateJson != lastStateJson
        if (!dispatch.shouldSend(now, firstFrame, back.isEnabled, hasEvents, stateChanged)) {
            return
        }
        val events = queue
        queue = JSONArray()
        val sent = gate
        drawing = true
        pendingSince = now
        lastStateJson = stateJson
        dispatch.markSent(now)
        v.evaluateJavascript("typeof window.airFrame==='function'?window.airFrame($stateJson,$events):'__pending__'") { result ->
            drawing = false
            if (!alive || !active) return@evaluateJavascript
            when (val rawOutcome = glassHealth.onRawResult(result)) {
                is CockpitGlassHealth.Outcome.Pending,
                is CockpitGlassHealth.Outcome.TransientNull -> {
                    lastStateJson = null
                    return@evaluateJavascript
                }
                is CockpitGlassHealth.Outcome.FatalFallback -> {
                    fallback(rawOutcome.reason)
                    return@evaluateJavascript
                }
                else -> Unit
            }
            try {
                val reply = JSONObject(requireNotNull(result))
                val glassMode = reply.optString("glassMode", "webgl")
                val glassReason = reply.optString("glassReason", "")
                reply.remove("glassMode")
                reply.remove("glassReason")
                when (val health = glassHealth.onGlassReport(glassMode, glassReason)) {
                    is CockpitGlassHealth.Outcome.Degraded -> {
                        if (lastLoggedDegradedReason != health.reason) {
                            lastLoggedDegradedReason = health.reason
                            Log.w("AirYoke", "WebGL 液态玻璃已降级(${health.reason})，已保留液态形变渲染")
                        }
                        if (health.shouldNotifyOnce) {
                            Toast.makeText(activity, "当前图形环境暂不支持折射，已切换轻量化液态渲染", Toast.LENGTH_SHORT).show()
                        }
                    }
                    is CockpitGlassHealth.Outcome.Restoring -> {
                        if (lastLoggedDegradedReason != "context_lost") {
                            lastLoggedDegradedReason = "context_lost"
                            Log.i("AirYoke", "WebGL 上下文恢复中，暂由轻量化液态层接管")
                        }
                    }
                    is CockpitGlassHealth.Outcome.WebGl -> {
                        if (lastLoggedDegradedReason != null) {
                            Log.i("AirYoke", "WebGL 液态玻璃已恢复")
                            lastLoggedDegradedReason = null
                        }
                    }
                    else -> Unit
                }
                if (firstFrame) {
                    firstFrame = false
                    b.root.removeCallbacks(timeout)
                }
                if (sent == gate) {
                    visible = true
                    back.isEnabled = reply.getBoolean("open")
                    if (reply.length() > 1 && activity.hasWindowFocus()) response(reply)
                }
                if (dispatch.shouldDrainAfterReply(queue.length() > 0)) {
                    flushUrgent()
                }
            } catch (e: JSONException) {
                fallback("界面数据无效",e)
            }
        }
    }

    /** 从可见画布的设计坐标换算到屏幕。只在按下二级入口时计算一次。 */
    fun sheetOrigin(rect: JSONArray): android.graphics.RectF {
        val host = b.cockpitHost
        val g = targetsFor(host.width, host.height).geometry
        val location = IntArray(2)
        host.getLocationOnScreen(location)
        fun x(i: Int) = location[0] + g.screenX(rect.getDouble(i).toFloat())
        fun y(i: Int) = location[1] + g.screenY(rect.getDouble(i).toFloat())
        return android.graphics.RectF(x(0),y(1),x(2),y(3))
    }

    fun pulse() { if (alive) { enqueue("pulse"); flushUrgent() } }
    private fun enqueue(phase: String, p: Int = 0, x: Float = 0f, y: Float = 0f, id: String = "") {
        if (queue.length() >= 128 && phase == "move") return
        queue.put(JSONArray().put(phase).put(p).put(x.toDouble()).put(y.toDouble()).put(id))
    }

    fun release() {
        if (!alive) return
        val ids = contacts.values.map { it.id }
        contacts.clear()
        if ("brake" in ids) brake(false)
        for (id in ids) axes[id]?.release()
        enqueue("cancelAll")
    }

    private fun stillOnButton(c: Contact, map: CockpitTouchTargets, x: Float, y: Float): Boolean {
        if (map.hit(x, y, f18, trim) != c.id) return false
        // 双用途按键滑出系统触摸容差后作废，不能把取消的长按解释成短按。
        if (!f18 || c.id !in HOLD_BUTTONS) return true
        return kotlin.math.hypot(x - c.startX, y - c.startY) * map.geometry.scale <= holdSlop
    }

    private fun touch(e: MotionEvent, map: CockpitTouchTargets) {
        val g = map.geometry
        val i = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (back.isEnabled && e.pointerCount > 1) { release(); return }
                val x = g.x(e.getX(i))
                val y = g.y(e.getY(i))
                val p = e.getPointerId(i)
                val id = if (back.isEnabled) "panel" else map.hit(x, y, f18, trim) ?: return
                if (contacts.values.any { it.id == id }) return
                if (axes[id]?.isEnabled == false || buttons[id]?.isEnabled == false) return
                if (id == "settings" || id == "aircraft") {
                    if (contacts.isNotEmpty()) return
                } else if (contacts.values.any { it.id == "settings" || it.id == "aircraft" }) return
                contacts[p] = Contact(id,e.eventTime,x,y)
                if (id == "brake") brake(true)
                axes[id]?.canvasTouch(MotionEvent.ACTION_DOWN,g.fraction(id,x,y,f18),e.getY(i))
                enqueue("down",p,x,y,id)
                flushUrgent()
            }
            MotionEvent.ACTION_MOVE -> {
                var moved = false
                for (index in 0 until e.pointerCount) {
                    val p = e.getPointerId(index)
                    val c = contacts[p] ?: continue
                    val x = g.x(e.getX(index))
                    val y = g.y(e.getY(index))
                    val axis = axes[c.id]
                    if (axis != null) {
                        if (!axis.isEnabled) {
                            contacts.remove(p)
                            axis.release()
                            enqueue("cancel",p,x,y,c.id)
                            moved = true
                            continue
                        }
                        axis.canvasTouch(MotionEvent.ACTION_MOVE,g.fraction(c.id,x,y,f18),e.getY(index))
                    } else if (c.id != "panel" && c.id != "brake" && !stillOnButton(c, map, x, y)) {
                        c.canceled = true
                    }
                    enqueue("move",p,x,y,c.id)
                    moved = true
                }
                if (moved) flushUrgent()
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val p = e.getPointerId(i)
                val c = contacts.remove(p) ?: return
                val x = g.x(e.getX(i))
                val y = g.y(e.getY(i))
                val id = c.id
                val axis = axes[id]
                val canceled = c.canceled || (e.flags and MotionEvent.FLAG_CANCELED) != 0 ||
                    (axis == null && id != "panel" && !stillOnButton(c, map, x, y))
                if (id == "brake") brake(false)
                if (axis != null) axis.canvasTouch(if (canceled) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP,
                    g.fraction(id,x,y,f18),e.getY(i))
                var longPress = false
                if (!canceled && id != "panel" && axis == null) {
                    val held = e.eventTime - c.at >= ViewConfiguration.getLongPressTimeout()
                    if (held && f18 && id in HOLD_BUTTONS) {
                        val target = if (id == "settings") b.settingsButton else buttons[id]
                        longPress = true
                        target?.takeIf { it.isEnabled }?.performLongClick()
                    }
                    if (!longPress) {
                        if (id == "aircraft" || id == "settings") {
                            gate++
                            back.isEnabled = true
                        } else buttons[id]?.takeIf { it.isEnabled }?.performClick()
                    }
                }
                enqueue(if (canceled || longPress) "cancel" else "up",p,x,y,id)
                flushUrgent()
            }
            MotionEvent.ACTION_CANCEL -> { release(); flushUrgent() }
        }
    }
}
