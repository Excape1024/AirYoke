package com.airyoke.ui.theme

import kotlin.math.pow
import kotlin.math.roundToInt

internal enum class Seed(val title: String, val light: Int, val dark: Int, val soft: Int, val softDark: Int) {
    BLUE("经典蓝", 0x007AFF, 0x2F95FF, 0x3B6BA5, 0x7EA9DE),
    AMBER("琥珀橙", 0xE8831A, 0xF79327, 0x9A632C, 0xD9A773),
    TEAL("座舱青", 0x0D9E8E, 0x26C2B0, 0x2E7A72, 0x72BDB3),
    INDIGO("靛蓝紫", 0x5856D6, 0x7A78FA, 0x5C5B9E, 0xA3A2DE),
    ROSE("玫瑰红", 0xE6335A, 0xFA5477, 0x9C4B5E, 0xDE8F9F),
    GREEN("翡翠绿", 0x22B547, 0x30CC58, 0x3F7D4C, 0x82C28E)
}

internal enum class Brightness(val title: String) { LIGHT("浅色"), DARK("深色"), BLACK("纯黑") }
internal enum class ColorStyle(val title: String) { VIVID("鲜明"), TINTED("浸润"), SOFT("柔和"), MONO("单色") }
internal fun opaque(rgb: Int) = rgb or -0x1000000
internal fun alpha(color: Int, a: Float) = (color and 0xffffff) or ((a.coerceIn(0f,1f)*255).roundToInt() shl 24)
internal fun mix(a: Int, b: Int, t: Float): Int {
    fun channel(shift: Int): Int {
        val x = a shr shift and 255
        return (x + ((b shr shift and 255) - x) * t.coerceIn(0f,1f)).roundToInt() shl shift
    }
    return opaque(channel(16) or channel(8) or channel(0))
}

internal data class FlClashTheme(
    val brightness: Brightness = Brightness.LIGHT,
    val style: ColorStyle = ColorStyle.VIVID,
    val seed: Seed = Seed.BLUE,
    val glass: Boolean = true,
    val clarity: Int = 82
) {
    fun colors(): Colors {
        val dark = brightness != Brightness.LIGHT
        val black = brightness == Brightness.BLACK
        val primary = opaque(when (style) {
            ColorStyle.MONO -> if (dark) 0xf2f2f7 else 0x18191d
            ColorStyle.SOFT -> if (dark) seed.softDark else seed.soft
            else -> if (dark) seed.dark else seed.light
        })
        val tint = if (style != ColorStyle.TINTED) 0f else if (dark) .10f else .075f
        fun surface(l: Int, d: Int, b: Int, scale: Float = 1f) =
            mix(if (black) b else if (dark) d else l, primary, tint * scale)
        fun pair(l: Int, d: Int) = opaque(if (dark) d else l)
        return Colors(surface(0xf1f2f6,0x111113,0,if (dark) .5f else 1f),
            surface(0xffffff,0x212125,0x161619,if (dark) 1f else .35f),
            surface(0xeff1f6,0x2e2f34,0x232428), surface(0xe4e7f0,0x3c3d44,0x313238),
            pair(0x17191f,0xf7f8fa), pair(0x6c707b,0x9c9ea6), primary,
            when {
                dark && style == ColorStyle.MONO -> opaque(0x141417)
                dark && style == ColorStyle.SOFT -> opaque(0x12141a)
                else -> -1
            }, pair(0x24be4f,0x32d761), pair(0xf58f05,0xff9f14), pair(0xf03833,0xfa473d),
            pair(0xfcfeff,0x383b42), if (dark) 1f else 0f)
    }
}

internal data class Colors(val page: Int, val card: Int, val block: Int, val inset: Int,
    val ink: Int, val muted: Int, val primary: Int, val onPrimary: Int, val green: Int,
    val amber: Int, val red: Int, val neutral: Int, val darkness: Float) {
    fun blend(b: Colors, f: Float) = Colors(
        mix(page,b.page,f), mix(card,b.card,f), mix(block,b.block,f), mix(inset,b.inset,f),
        mix(ink,b.ink,f), mix(muted,b.muted,f), mix(primary,b.primary,f), mix(onPrimary,b.onPrimary,f),
        mix(green,b.green,f), mix(amber,b.amber,f), mix(red,b.red,f), mix(neutral,b.neutral,f),
        darkness + (b.darkness - darkness)*f)
}

/** 面板只依赖明暗模式。透明度控制按钮和机型菜单，二者各自只染色一次。 */
internal class Optics(clarity: Int, darkness: Float) {
    val c = clarity.coerceIn(0,100) / 100f
    val neutral = .90f * (1f - c.pow(.82f))
    val active = .95f - .83f * c.pow(.92f)
    val frost = (1f - c).pow(1.35f) * 11.5f
    val haze = (1f - c).pow(1.55f) * .42f
    val panelAlpha = .88f - .10f * darkness
    val panelFrost = 5.2f + .8f * darkness
    val panelHaze = .22f
    fun activeInk(p: Colors, accent: Int, glass: Boolean): Int {
        if (!glass) return p.onPrimary
        val shift = ((c - .62f) / .28f).coerceIn(0f,1f)
        return mix(p.onPrimary, mix(mix(0,accent,.72f),p.ink,p.darkness), shift)
    }
}
