package com.airyoke.ui

import android.content.Context
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import com.airyoke.ui.theme.*
import kotlin.math.exp

/** 外观即时生效，独立于必须明确保存的操纵草稿。 */
internal object Palette : Choreographer.FrameCallback {
    var theme = FlClashTheme()
        private set
    var p = theme.colors()
        private set
    var optics = Optics(theme.clarity,p.darkness)
        private set
    private var from = p
    private var to = p
    private var start = 0L
    private val roots = mutableSetOf<View>()
    private const val FILE = "airyoke.glass.theme.v1"
    fun attach(root: View) {
        if (roots.isEmpty()) {
            val s = root.context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            theme = FlClashTheme(Brightness.entries.getOrNull(s.getInt("brightness",0)) ?: Brightness.LIGHT,
                ColorStyle.entries.getOrNull(s.getInt("style",0)) ?: ColorStyle.VIVID,
                Seed.entries.getOrNull(s.getInt("seed",0)) ?: Seed.BLUE, s.getBoolean("glass",true),
                s.getInt("clarity",82).coerceIn(0,100))
            p = theme.colors()
            to = p
            optics = Optics(theme.clarity,p.darkness)
        }
        roots.add(root)
        refresh(root)
    }
    fun detach(root: View) {
        roots.remove(root)
        if (roots.isEmpty()) Choreographer.getInstance().removeFrameCallback(this)
    }
    fun change(value: FlClashTheme, persist: Boolean = true) {
        theme = value
        if (persist) save()
        val target = value.colors()
        if (target != to) {
            from = p
            to = target
            start = System.nanoTime()
            Choreographer.getInstance().apply { removeFrameCallback(this@Palette); postFrameCallback(this@Palette) }
        }
        update()
    }
    fun save() {
        val s = roots.firstOrNull()?.context?.getSharedPreferences(FILE,Context.MODE_PRIVATE) ?: return
        s.edit().putInt("brightness",theme.brightness.ordinal).putInt("style",theme.style.ordinal)
            .putInt("seed",theme.seed.ordinal).putBoolean("glass",theme.glass)
            .putInt("clarity",theme.clarity).apply()
    }
    override fun doFrame(frameTimeNanos: Long) {
        val t = (frameTimeNanos-start).coerceAtLeast(0) / 1e9f
        p = if (t >= .34f) to else from.blend(to, 1f-exp(-t/.085f))
        update()
        if (p != to && roots.isNotEmpty()) Choreographer.getInstance().postFrameCallback(this)
    }
    private fun update() {
        optics = Optics(theme.clarity,p.darkness)
        roots.forEach { refresh(it) }
    }
    private fun refresh(view: View) {
        (view as? Themed)?.recolor()
        view.invalidate()
        if (view is ViewGroup) for (i in 0 until view.childCount) refresh(view.getChildAt(i))
    }

    val Label get() = p.ink
    val Value get() = p.ink
    val Muted get() = p.muted
    val Track get() = p.inset
    val Idle get() = p.muted
    val Positive get() = p.primary
    val Negative get() = p.amber
}
internal interface Themed { fun recolor() }
