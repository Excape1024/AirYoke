package com.airyoke.ui.glass

import android.graphics.*
import android.util.Log
import androidx.core.graphics.withTranslation
import com.airyoke.ui.Palette
import com.airyoke.ui.theme.*
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal enum class Material { BUTTON, LENS, ROLLER, SEGMENT, PICKER, SHEET, MENU }
internal class Drop {
    var x = 0f; var y = 0f; var hw = 0f; var hh = 0f; var r = 0f
    var tint = 0; var active = 0f; var lift = 0f; var hover = 0f
    fun place(cx: Float, cy: Float, halfW: Float, halfH: Float, radius: Float,
              color: Int = Palette.p.primary, amount: Float = 0f, pressed: Float = 0f, over: Float = 0f) {
        x = cx; y = cy; hw = halfW; hh = halfH; r = minOf(radius,hw,hh)
        tint = color; active = amount.coerceIn(0f,1f)
        lift = pressed.coerceIn(0f,1f); hover = over.coerceIn(0f,1f)
    }
}

/**
 * 每个小区域拥有一对独立节点。底槽只录一次，显示列表的第二个引用用于折射。
 * 自动按激活水滴包围盒扩展渲染节点边界，按下膨胀或滑块拉伸/过冲时绝不被切出方角。
 */
internal class LiquidGlassShader(private val dp: Float, capacity: Int = 1) {
    val drops = Array(capacity) { Drop() }
    val first get() = drops[0]
    private val source = RenderNode("玻璃底槽")
    private val surface = RenderNode("折射层")
    private var shader: RuntimeShader? = null
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private val vectors = Array(3) { FloatArray(capacity * 4) }
    private val code by lazy { program(capacity) }

    fun draw(canvas: Canvas, w: Int, h: Int, kind: Material, base: Int, count: Int = 1,
             strength: Float = 1f, sampleOnly: Boolean = false, relief: Boolean = false, background: (Canvas) -> Unit) {
        if (w <= 0 || h <= 0 || strength <= .005f) return
        val fx = if (enabled && canvas.isHardwareAccelerated && count > 0) {
            shader ?: try {
                RuntimeShader(code).also { shader = it }
            } catch (e: RuntimeException) {
                if (!unavailable) {
                    unavailable = true
                    Log.e("AirYoke", "设备无法编译原生 AGSL 玻璃着色器，已保留液态形变并切换轻量绘制", e)
                }
                null
            }
        } else null
        if (fx == null) {
            if (!sampleOnly) background(canvas)
            flat(canvas,kind,count,strength)
            return
        }

        val box = renderBounds(w, h, ceil(4f * dp), drops, count)
        val ox = box.ox; val oy = box.oy; val rw = box.rw; val rh = box.rh

        source.setPosition(0,0,rw,rh)
        val bg = source.beginRecording()
        try {
            bg.translate(-ox,-oy)
            background(bg)
        } finally { source.endRecording() }
        if (!sampleOnly) {
            canvas.withTranslation(ox, oy) { drawRenderNode(source) }
        }

        val p = Palette.p
        val o = Palette.optics
        val lens = kind == Material.PICKER || kind == Material.LENS || kind == Material.ROLLER || kind == Material.SEGMENT
        val sheet = kind == Material.SHEET
        val menu = kind == Material.MENU
        for (i in drops.indices) {
            val a = drops[i]
            val k = i*4
            val v = vectors[0]; val m = vectors[1]; val rgba = vectors[2]
            v[k] = (a.x-ox)/dp; v[k+1] = (a.y-oy)/dp; v[k+2] = a.hw/dp; v[k+3] = a.hh/dp
            val prev = drops[maxOf(i-1,0)]
            m[k] = a.r/dp
            m[k+1] = if (kind == Material.BUTTON && i > 0)
                12.5f * maxOf(a.lift,prev.lift) + 5f * maxOf(a.hover,prev.hover) else 0f
            m[k+2] = maxOf(a.lift,a.hover); m[k+3] = if (i < count && a.hw > 0 && a.hh > 0) 1f else 0f
            val color = if (sheet) p.card else mix(p.neutral,a.tint,a.active)
            rgba[k] = Color.red(color)/255f; rgba[k+1] = Color.green(color)/255f; rgba[k+2] = Color.blue(color)/255f
            rgba[k+3] = when {
                sheet -> o.panelAlpha
                menu -> max(.50f, o.neutral*.78f)
                kind == Material.PICKER -> .035f
                kind == Material.LENS || kind == Material.ROLLER -> a.active * (1f - .94f * a.lift)
                kind == Material.SEGMENT -> .90f * (1f - a.lift) * (1f - .94f * a.lift)
                else -> o.neutral + (o.active-o.neutral)*a.active
            }
        }
        fx.setFloatUniform("boxes",vectors[0])
        fx.setFloatUniform("metrics",vectors[1])
        fx.setFloatUniform("tints",vectors[2])
        fx.setFloatUniform("viewport",rw/dp,rh/dp,dp,p.darkness)
        fx.setFloatUniform("back",Color.red(base)/255f,Color.green(base)/255f,Color.blue(base)/255f)
        val lensAmt = .90f + .65f * first.lift
        when (kind) {
            Material.LENS -> fx.setFloatUniform("optics",-11f*lensAmt,11.5f*(.94f+.24f*first.lift),0f,6.4f*min(lensAmt,1.35f))
            Material.ROLLER -> fx.setFloatUniform("optics",-9.5f*lensAmt,11f*(.94f+.22f*first.lift),0f,4.4f*min(lensAmt,1.30f))
            Material.PICKER -> fx.setFloatUniform("optics",-9.8f*(.62f+.38f*first.lift),9.5f,0f,1.4f*first.lift)
            Material.SEGMENT -> fx.setFloatUniform("optics",-7.8f*lensAmt,9.5f*(.94f+.20f*first.lift),0f,1.6f*min(first.lift,1f))
            Material.MENU -> fx.setFloatUniform("optics",54f,17.5f,min(o.frost*.65f,6f).coerceAtLeast(3f),2.5f)
            Material.SHEET -> fx.setFloatUniform("optics",48f,16f,o.panelFrost,2.2f)
            Material.BUTTON -> fx.setFloatUniform("optics",48f,14f,o.frost,3.7f)
        }
        val mode = when { sheet -> 1f; menu -> -2f; kind == Material.PICKER -> -1f; else -> 0f }
        fx.setFloatUniform("flags",mode,if (relief) -1f else if (kind==Material.SEGMENT || kind==Material.ROLLER) 1f else 0f,
            when { sheet -> o.panelHaze; menu || lens -> 0f; else -> o.haze },strength.coerceIn(0f,1f))
        surface.setPosition(0,0,rw,rh)
        val layer = surface.beginRecording()
        try { layer.drawRenderNode(source) } finally { surface.endRecording() }
        // RenderEffect 在创建时取得本帧统一变量的快照，着色器本身常驻。
        surface.setRenderEffect(RenderEffect.createRuntimeShaderEffect(fx,"uBg"))
        canvas.withTranslation(ox, oy) { drawRenderNode(surface) }
    }

    private fun flat(canvas: Canvas, kind: Material, count: Int, strength: Float) {
        val p = Palette.p
        val s = strength.coerceIn(0f, 1f)
        val isDark = p.darkness > .5f
        val rimColor = if (isDark) Color.argb((84 * s).toInt(), 255, 255, 255)
            else Color.argb((180 * s).toInt(), 255, 255, 255)
        for (i in 0 until count) {
            val a = drops[i]
            if (a.hw <= 0f || a.hh <= 0f) continue
            bounds.set(a.x - a.hw, a.y - a.hh, a.x + a.hw, a.y + a.hh)
            val fill = when (kind) {
                Material.BUTTON -> alpha(mix(p.block, a.tint, a.active), (.88f - .12f * a.lift) * s)
                Material.SHEET, Material.MENU -> alpha(p.card, .94f * s)
                Material.SEGMENT -> alpha(mix(Color.WHITE, a.tint, (1f - a.lift).coerceIn(0f, 1f)), (.88f - .38f * a.lift) * s)
                Material.LENS, Material.ROLLER -> {
                    val base = if (a.active > .05f) mix(p.neutral, a.tint, a.active) else Color.WHITE
                    val fillAlpha = if (a.active > .05f) (.38f * (1f - .55f * a.lift)) else (if (isDark) .22f else .46f)
                    alpha(base, fillAlpha * s)
                }
                Material.PICKER -> alpha(a.tint, .18f * s)
            }
            brush.style = Paint.Style.FILL
            brush.color = fill
            canvas.drawRoundRect(bounds, a.r, a.r, brush)
            if (kind == Material.LENS || kind == Material.ROLLER || kind == Material.BUTTON || kind == Material.SEGMENT) {
                brush.style = Paint.Style.STROKE
                brush.strokeWidth = 1.25f * dp
                brush.color = rimColor
                canvas.drawRoundRect(bounds, a.r, a.r, brush)
                brush.style = Paint.Style.FILL
            }
        }
    }

    internal data class RenderBounds(val ox: Float, val oy: Float, val rw: Int, val rh: Int)

    companion object {
        private var unavailable = false
        val enabled get() = Palette.theme.glass && !unavailable

        /** 按激活水滴的实际形变包围盒扩展绘制区，确保任何按钮按压膨胀或滑块过冲都不被裁切。 */
        internal fun renderBounds(w: Int, h: Int, pad: Float, drops: Array<Drop>, count: Int): RenderBounds {
            var minX = 0f; var minY = 0f; var maxX = w.toFloat(); var maxY = h.toFloat()
            val nActive = min(count, drops.size)
            for (i in 0 until nActive) {
                val a = drops[i]
                if (a.hw > 0f && a.hh > 0f) {
                    minX = min(minX, a.x - a.hw - pad)
                    minY = min(minY, a.y - a.hh - pad)
                    maxX = max(maxX, a.x + a.hw + pad)
                    maxY = max(maxY, a.y + a.hh + pad)
                }
            }
            val ox = floor(minX)
            val oy = floor(minY)
            return RenderBounds(ox, oy, ceil(maxX - ox).toInt().coerceAtLeast(1), ceil(maxY - oy).toInt().coerceAtLeast(1))
        }
        // 仅按实际组大小生成固定循环，避免动态下标和设备间循环展开差异。
        private fun program(n: Int) = """
            uniform shader uBg;
            uniform float4 boxes[$n];
            uniform float4 metrics[$n];
            uniform float4 tints[$n];
            uniform float4 viewport;
            uniform float4 optics;
            uniform float4 flags;
            uniform float3 back;
            float ramp(float low, float high, float value) {
                float t = clamp((value-low)/max(.0001,high-low),0.0,1.0);
                return t*t*(3.0-2.0*t);
            }
            float3 tap(float2 p) {
                float2 at = clamp(p*viewport.z,float2(0.5),viewport.xy*viewport.z-0.5);
                float4 s = uBg.eval(at);
                return s.rgb + back*(1.0-s.a);
            }
            float3 sampleBg(float2 p, float f) {
                float3 base = tap(p);
                if (f < 0.18) return base;
                return (base*2.0 + tap(p+float2(.37,.14)*f) + tap(p+float2(-.14,.55)*f)
                    + tap(p+float2(-.66,-.16)*f) + tap(p+float2(.28,-.73)*f)
                    + tap(p+float2(.81,.51)*f) + tap(p+float2(-.59,-.84)*f))*.125;
            }
            half4 main(float2 xy) {
                float2 pt = xy/viewport.z;
                float dist = 100000.0;
                float2 normal = float2(0,1);
                float4 tint = float4(0);
                float minor = 1.0;
                float lift = 0.0;
                float relY = 0.0;
                for (int i=0; i<$n; ++i) {
                    float4 b = boxes[i];
                    float4 m = metrics[i];
                    if (m.w > 0.5) {
                        float2 v = pt-b.xy;
                        float2 q = abs(v)-b.zw+m.x;
                        float2 corner = max(q,float2(0));
                        float len = length(corner);
                        float di = len+min(max(q.x,q.y),0.0)-m.x;
                        float2 ni = sign(v)*(len>.001 ? corner/max(len,.001) :
                            (q.x>q.y ? float2(1,0) : float2(0,1)));
                        float h = clamp(.5+.5*(di-dist)/max(m.y,.001),0.0,1.0);
                        dist = mix(di,dist,h)-m.y*h*(1.0-h);
                        normal = mix(ni,normal,h);
                        tint = mix(tints[i],tint,h);
                        lift = mix(m.z,lift,h);
                        minor = mix(min(b.z,b.w),minor,h);
                        relY = mix(v.y/max(b.w,.001),relY,h);
                    }
                }
                if (dist > .75) return half4(0);
                normal /= max(length(normal),.001);
                float dark = viewport.w;
                bool lens = optics.x < 0.0;
                bool modal = flags.x>.5;
                float inset = max(0.0,-dist);
                float bevel = max(min(optics.y,minor*.72),.001);
                float rise = 1.0-clamp(inset/bevel,0.0,1.0);
                float steep = 1.0-sqrt(max(1.0-rise*rise,0.0));
                float shoulder = bevel*(lens ? .85 : .9);
                float ring = ramp(0.0,shoulder,inset)*(1.0-ramp(shoulder,minor*(lens?1.15:1.25),inset));
                float2 shift;
                if (lens) {
                    float mag = -optics.x;
                    float wrap = min(mag*1.85,minor*1.28)*steep;
                    shift = flags.y>.5 ? float2(normal.x*(mag*.55*ring-wrap),-normal.y*min(wrap*.58,minor*.65))
                        : normal*(mag*.52*ring-wrap);
                } else {
                    float depth = min(optics.x*(1.0+.32*lift),minor*1.48)*steep;
                    shift = normal*((modal?0.0:3.2+5.5*lift)*ring-depth);
                }
                // 列表透镜放大中心，折射集中在外缘，划过文字时不会出现两套字。
                if (flags.x < -.5 && flags.x > -1.5) {
                    shift = normal*(dot(shift,normal)*rise*.22) - (pt-boxes[0].xy)*(.032*lift*ramp(0.0,5.0,inset));
                }
                float2 at = pt+shift;
                float frost = optics.z*(1.0-.65*lift)+(lens?(flags.y>.5?.35:.75):.45)*rise*rise;
                float3 c;
                float reach = lens ? min(minor*.82,13.0) : (modal?12.0:10.5);
                if (inset<reach && optics.w>.05) {
                    float hold = reach*.65;
                    float fade = (.62+.38*abs(normal.y)*max(1.0-inset/max(hold,1.0),0.0))*(1.0-ramp(hold,reach,inset));
                    float2 part = (normal.yx*.62+normal*.38)*.56*optics.w*fade*(.55+.75*steep)*(1.0+.25*lift);
                    c = float3(sampleBg(at+part,frost*.65).r,sampleBg(at+part*.14,frost*.65).g,sampleBg(at-part,frost*.65).b);
                } else {
                    c = sampleBg(at,frost);
                }
                if (flags.z>.01) c = mix(c,sampleBg(at,6.0),flags.z);
                c = mix(float3(dot(c,float3(.2126,.7152,.0722))),c,lens?1.28:mix(1.22,1.65,dark))*(1.0+dark*(lens?.18:.08));
                if (lens) c *= 1.0-mix(.055,.10,dark)*abs(normal.x)*exp(-inset/3.5);
                float chroma = clamp((max(max(tint.r,tint.g),tint.b)-min(min(tint.r,tint.g),tint.b))*2.4,0.0,1.0);
                float3 pure = mix(c*float3(.988,.994,1.0),c+float3(.032,.038,.055),dark);
                float3 jewel = mix(tint.rgb*.92,min(tint.rgb*1.12+.04,float3(1)),1.0-ramp(-.95,.92,relY));
                float3 dyed = mix(c*(.48+.64*tint.rgb),jewel,.62);
                float opa = clamp(tint.a*(1.0-.24*lift)*(.90+.28*rise*rise),0.0,.96);
                float3 colored = mix(pure,mix(dyed,jewel,min(tint.a*1.15,1.0)),opa);
                float3 glass = modal ? mix(pure,tint.rgb,tint.a*(1.0-.42*steep)) : mix(mix(pure,tint.rgb,tint.a),colored,chroma);
                // 菜单边缘保持清透，文字区域压低底层仪表的对比度。
                if (flags.x < -1.5) glass = mix(glass,back,.70*ramp(0.0,13.0,inset));
                if (flags.x < -.5 && flags.x > -1.5) {
                    glass = mix(glass,float3(1),(.26-.16*dark)*(1.0-ramp(-1.0,.62,relY)));
                }
                float facing = dot(normal,float2(-.58,-.8146));
                float glow = pow(abs(facing),3.0);
                float rim = exp(-inset*1.38);
                float band = exp(-abs(inset-2.1)*1.9);
                glass *= 1.0-(.13+.14*(1.0-glow))*exp(-inset*3.1)-.055*rise;
                glass = mix(glass,float3(1),clamp((.26+.68*glow)*rim+(.05+.21*glow)*band,0.0,1.0));
                if (flags.y < -.5) {
                    // 只增强座舱按键的弧面高光，不改变主题页及透明度曲线。
                    float upper = (1.0-ramp(-.97,-.20,relY))*.34;
                    glass = mix(glass,float3(1),upper*(1.0-.48*dark));
                    glass *= 1.0-.095*ramp(.28,.92,relY)*(1.0-rim);
                    glass = mix(glass,float3(1),.43*exp(-abs(inset-1.05)*2.1));
                }
                float mask = (1.0-ramp(-.52,.52,dist*viewport.z))*flags.w;
                return half4(clamp(glass,0.0,1.0)*mask,mask);
            }
        """.trimIndent()
    }
}
