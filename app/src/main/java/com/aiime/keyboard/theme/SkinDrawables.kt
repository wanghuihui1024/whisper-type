package com.aiime.keyboard.theme

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import androidx.core.graphics.ColorUtils
import kotlin.math.max

/**
 * 代码里现画的键盘背景。
 *
 * 之前这些都放在 res/drawable 的 shape 里、颜色写死成 @color/xxx，
 * 只能跟着系统深浅色走。皮肤要能做到「同一台机器上任意配色」，
 * 所以改成按 [SkinPalette] 现画一份，换皮肤只要重新构建视图。
 *
 * 玻璃皮肤（[SkinPalette.glass]）走另一条分支：
 * 底板是雾面 + 几团柔和光斑（[GlassBackdropDrawable]），键帽是带顶缘高光的
 * 半透明块。光斑用径向渐变画到透明，不依赖 BlurMaskFilter，
 * 在没有硬件模糊的老机器上也能正常出图。
 */
object SkinDrawables {

    private fun dp(value: Float): Float = value * SkinManager.density

    /**
     * 磨砂颗粒：一张 96×96 的透明噪点图，平铺后当作玻璃表面的「雾面」。
     * 只画在玻璃底板上（键帽上不铺，否则小字发毛）。
     * 用固定种子，保证每次重建都是同一张图，不会闪。
     */
    private val grainShader: Shader by lazy {
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val random = java.util.Random(0x5EED)
        val pixels = IntArray(size * size)
        for (i in pixels.indices) {
            val alpha = random.nextInt(60)          // 0..59，叠在雾面上就是砂面质感
            pixels[i] = (alpha shl 24) or 0x00FFFFFF
        }
        bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
        BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    private fun body(
        color: Int,
        radiusDp: Float,
        stroke: Int? = null,
        oval: Boolean = false
    ): GradientDrawable = GradientDrawable().apply {
        shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
        setColor(color)
        if (oval) {
            setSize(dp(6f).toInt(), dp(6f).toInt())
        } else {
            cornerRadius = dp(radiusDp)
        }
        if (stroke != null) setStroke(dp(1f).toInt().coerceAtLeast(1), stroke)
    }

    /**
     * 玻璃键帽：上亮下暗的竖向渐变 + 一圈浅描边。
     * 这块渐变就是「玻璃顶面反光」的全部来源，比纯色块更像一块压出来的玻璃。
     */
    private fun glassBody(
        color: Int,
        radiusDp: Float,
        stroke: Int,
        lift: Float = 0.22f
    ): GradientDrawable {
        val top = ColorUtils.blendARGB(color, Color.WHITE, lift)
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(top, color)
        ).apply {
            cornerRadius = dp(radiusDp)
            setStroke(dp(1f).toInt().coerceAtLeast(1), stroke)
        }
    }

    /** 玻璃键帽统一用皮肤描边色；强调键用一层更亮的高光边。 */
    private fun glassStroke(p: SkinPalette, accent: Boolean = false): Int =
        if (accent) ColorUtils.setAlphaComponent(Color.WHITE, 0x5C) else p.stroke

    private fun ripple(p: SkinPalette, content: Drawable): Drawable =
        RippleDrawable(ColorStateList.valueOf(p.ripple), content, null)

    /**
     * 键位之间的呼吸缝用 InsetDrawable 画，而不是给每个键加 margin。
     *
     * 加 margin 的话键与键之间那 4dp、行与行之间那 6dp 是「没有主人的地块」，
     * 手指落在缝里就什么都不发生 —— 这正是「明明按了却没输入」的主因之一。
     * 改成 inset 后，每个像素都归属于某个键，缝只是视觉上的留白。
     */
    private fun inset(d: Drawable, hDp: Float = 2f, vDp: Float = 3f): Drawable =
        InsetDrawable(d, dp(hDp).toInt(), dp(vDp).toInt(), dp(hDp).toInt(), dp(vDp).toInt())

    /**
     * 键盘底板：顶部两个大圆角，和手机输入法常见形态一致。
     * [radiusDp] / [roundAll] 给设置页的小样用（四角都要圆，而且更小）。
     */
    fun keyboardBg(
        p: SkinPalette,
        radiusDp: Float = 20f,
        roundAll: Boolean = false
    ): Drawable {
        if (p.glass != GlassStyle.NONE) {
            val dark = ColorUtils.calculateLuminance(p.surface) < 0.35f
            // 流光：底板自己发光（叠光斑）；透明：只留一层薄玻璃，光斑全部去掉
            val spots = when (p.glass) {
                GlassStyle.FLOW -> if (dark) DARK_SPOTS else LIGHT_SPOTS
                else -> emptyList()
            }
            return GlassBackdropDrawable(
                base = p.surface,
                spots = spots,
                cornerPx = dp(radiusDp),
                roundAll = roundAll,
                // 流光：底部压厚一点；透明：整块做「上透下实」的竖向渐变（顶部能看见底图）
                sink = p.glass == GlassStyle.FLOW,
                topBase = if (p.glass == GlassStyle.CLEAR) {
                    ColorUtils.setAlphaComponent(
                        p.surface,
                        (Color.alpha(p.surface) * 0.6f).toInt()
                    )
                } else null,
                // 透明皮的顶边要有一条亮边，不然整块玻璃没有边界，像糊上去的一层白
                rim = if (p.glass == GlassStyle.CLEAR) {
                    ColorUtils.setAlphaComponent(Color.WHITE, if (dark) 0x45 else 0x8C)
                } else null,
                rimWidthPx = dp(1.2f),
                innerShade = if (p.glass == GlassStyle.CLEAR && !dark) 0x12000000 else null,
                // 毛玻璃的那层「雾」：不靠底图，自己带一点冷色 + 细颗粒。
                // 纯白页面上如果只做透明，白玻璃压白底 = 白，用户只会看到一片死白；
                // 有了这层雾，底下是什么都能看出「一块磨砂玻璃」。
                frostTint = if (p.glass == GlassStyle.CLEAR) {
                    if (dark) 0x1AFFFFFF else 0x249BAFC4
                } else null,
                grain = p.glass == GlassStyle.CLEAR
            )
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(p.surface)
            cornerRadii = if (roundAll) {
                floatArrayOf(dp(radiusDp), dp(radiusDp), dp(radiusDp), dp(radiusDp),
                    dp(radiusDp), dp(radiusDp), dp(radiusDp), dp(radiusDp))
            } else {
                floatArrayOf(dp(radiusDp), dp(radiusDp), dp(radiusDp), dp(radiusDp), 0f, 0f, 0f, 0f)
            }
        }
    }

    /** 内嵌面板的底：流光再盖一层雾（怕光斑抢字），透明就直接用皮肤自带的薄纱。 */
    fun panelBg(p: SkinPalette): Drawable = when (p.glass) {
        GlassStyle.FLOW -> body(ColorUtils.setAlphaComponent(p.surface, 0xE0), 0f)
        GlassStyle.CLEAR -> body(p.surface, 0f)
        GlassStyle.NONE -> body(p.surface, 0f)
    }

    /**
     * 透明皮（照着微信输入法那个透明版）的键帽：几乎纯白、几乎无描边，
     * 下面垫 1.5dp 的浅投影，让键在乳白底板上「浮」起来而不是靠边框区分。
     * 投影占据的是键位内缩留白，不会压到相邻键。
     */
    private fun clearKey(p: SkinPalette, accent: Boolean, radiusDp: Float): Drawable {
        val fill = glassBody(
            if (accent) p.accent else p.keyBg,
            radiusDp,
            if (accent) glassStroke(p, true) else ColorUtils.setAlphaComponent(Color.WHITE, 0x2E),
            if (accent) 0.28f else 0.4f
        )
        val shadow = GradientDrawable().apply {
            cornerRadius = dp(radiusDp)
            setColor(if (accent) 0x3D000000 else 0x24000000)
        }
        return LayerDrawable(arrayOf(shadow, fill)).apply {
            setLayerInset(1, 0, 0, 0, dp(2f).toInt())
        }
    }

    private fun anyKey(p: SkinPalette, accent: Boolean, radiusDp: Float): Drawable = when (p.glass) {
        GlassStyle.CLEAR -> clearKey(p, accent, radiusDp)
        GlassStyle.FLOW -> glassBody(
            if (accent) p.accent else p.keyBg,
            radiusDp,
            glassStroke(p, accent),
            if (accent) 0.3f else 0.22f
        )
        GlassStyle.NONE -> body(if (accent) p.accent else p.keyBg, radiusDp)
    }

    /** 普通键 */
    fun key(p: SkinPalette): Drawable = ripple(p, anyKey(p, accent = false, radiusDp = 9f))

    /** 主操作键（回车 / 发送），用强调色填充 */
    fun keyAccent(p: SkinPalette): Drawable = ripple(p, anyKey(p, accent = true, radiusDp = 9f))

    /** 设置页小样用的键块：不内缩、不带涟漪，只负责「看起来像」。 */
    fun keyFlat(p: SkinPalette, radiusDp: Float, accent: Boolean = false): Drawable =
        anyKey(p, accent, radiusDp)

    /** 键盘键位专用：带内缩留白，让整格都可点（见 [inset]）。 */
    fun keyInset(p: SkinPalette): Drawable = inset(key(p))

    fun keyAccentInset(p: SkinPalette): Drawable = inset(keyAccent(p))

    /**
     * 选中态的键帽：圆角跟普通键一样是 9dp，只把底色换成浅强调色。
     *
     * 原来是按「胶囊」画的（999dp 圆角），放在中英切换键上就跟旁边的键不一样——
     * 别的键都是小圆角方块，只有它一个圆成椭圆，看着像另一套控件。
     */
    fun keySoftInset(p: SkinPalette): Drawable = inset(
        ripple(
            p,
            if (p.glass != GlassStyle.NONE) glassBody(p.accentSoft, 9f, p.stroke) else body(p.accentSoft, 9f)
        )
    )

    fun pillAccentInset(p: SkinPalette): Drawable = inset(
        ripple(
            p,
            if (p.glass != GlassStyle.NONE) glassBody(p.accentSoft, 999f, p.stroke) else body(p.accentSoft, 999f)
        )
    )

    /** 胶囊：选中态、小标签的背景 */
    fun pillSoft(p: SkinPalette): Drawable = ripple(
        p,
        if (p.glass != GlassStyle.NONE) body(p.surfaceVariant, 999f, p.stroke) else body(p.surfaceVariant, 999f)
    )

    fun pillAccent(p: SkinPalette): Drawable = ripple(
        p,
        if (p.glass != GlassStyle.NONE) body(p.accentSoft, 999f, p.stroke) else body(p.accentSoft, 999f)
    )

    /** 回复卡片 */
    fun chip(p: SkinPalette): Drawable = ripple(
        p,
        if (p.glass != GlassStyle.NONE) glassBody(p.surfaceVariant, 14f, p.stroke, 0.16f)
        else body(p.surfaceVariant, 14f, p.stroke)
    )

    /** 可点击的卡片（带描边） */
    fun cardClick(p: SkinPalette): Drawable = ripple(
        p,
        if (p.glass != GlassStyle.NONE) glassBody(p.surfaceVariant, 18f, p.stroke, 0.14f)
        else body(p.surface, 18f, p.stroke)
    )

    /** 输入框 / 手写板这类凹陷区域 */
    fun field(p: SkinPalette): Drawable =
        if (p.glass != GlassStyle.NONE) glassBody(p.surfaceVariant, 12f, p.stroke, 0.08f)
        else body(p.surfaceVariant, 12f, p.stroke)

    fun card(p: SkinPalette): Drawable =
        if (p.glass != GlassStyle.NONE) glassBody(p.surfaceVariant, 18f, p.stroke, 0.12f)
        else body(p.surface, 18f, p.stroke)

    /** 手写按钮的选中态 */
    fun hwActive(p: SkinPalette): Drawable =
        if (p.glass != GlassStyle.NONE) body(p.accentSoft, 8f, p.stroke) else body(p.accentSoft, 8f)

    /** 行选中态（设置页的单选行） */
    fun rowSelected(p: SkinPalette): Drawable = ripple(
        p,
        if (p.glass != GlassStyle.NONE) body(p.accentSoft, 14f, p.stroke) else body(p.accentSoft, 14f)
    )

    fun dot(p: SkinPalette): Drawable = body(p.success, 0f, oval = true)

    fun tag(p: SkinPalette): Drawable =
        if (p.glass != GlassStyle.NONE) body(p.accentSoft, 6f, p.stroke) else body(p.accentSoft, 6f)

    /** 引导气泡（含上方小三角）：「工具」入口一次性的提示，压在键位上要有边界感 */
    fun hintBubble(p: SkinPalette): Drawable = body(p.accentSoft, 10f, p.stroke)

    fun primaryButton(p: SkinPalette): Drawable = ripple(
        p,
        if (p.glass != GlassStyle.NONE) glassBody(p.accent, 16f, glassStroke(p, true), 0.3f) else body(p.accent, 14f)
    )

    // region 玻璃底板

    /** 一团光斑：位置和半径都是相对底板宽高的比例，换屏幕尺寸不用重调。 */
    private class Spot(val fx: Float, val fy: Float, val fr: Float, val color: Int)

    /** 白天的光斑：冰蓝 + 淡紫 + 薄荷 + 一点粉，像玻璃后面有层汽水。 */
    private val LIGHT_SPOTS = listOf(
        Spot(0.02f, -0.18f, 0.92f, 0x5C6FA8FF),
        Spot(0.98f, 0.06f, 0.86f, 0x4DB79BFF),
        Spot(0.16f, 1.00f, 0.88f, 0x3D7FE3E8),
        Spot(0.92f, 0.86f, 0.72f, 0x33FFB3D1)
    )

    /** 夜间的光斑：深空里透出的蓝紫，压低亮度只留一点存在感。 */
    private val DARK_SPOTS = listOf(
        Spot(0.00f, -0.20f, 0.95f, 0x8C4E86FF.toInt()),
        Spot(1.00f, 0.02f, 0.90f, 0x70965CFF.toInt()),
        Spot(0.14f, 1.02f, 0.88f, 0x5933C6D8),
        Spot(0.94f, 0.88f, 0.74f, 0x40FF7AAE)
    )

    /**
     * 雾面玻璃底板。
     *
     * 纯色打底 → 四团径向渐变叠上去（边缘透明，所以是「柔光」而不是「光球」）
     * → 顶部再压一道很淡的白，做出玻璃顶边那一层厚度。
     * 渐变对象按尺寸缓存，键盘重绘时不会反复 new。
     */
    private class GlassBackdropDrawable(
        private val base: Int,
        private val spots: List<Spot>,
        private val cornerPx: Float,
        private val roundAll: Boolean,
        private val sink: Boolean = false,
        /** 非空时用「上→下」竖向渐变打底：顶部透、底部实（透明皮用）。 */
        private val topBase: Int? = null,
        /** 顶边亮线：透明皮靠它把玻璃的边勾出来。 */
        private val rim: Int? = null,
        private val rimWidthPx: Float = 0f,
        /**
         * 玻璃边缘的内侧阴影：纯白页面上「半透明白」和「白」肉眼看不出差别，
         * 靠这圈压在裁剪内侧的暗边，才看得出键盘是一块盖在页面上的玻璃片。
         */
        private val innerShade: Int? = null,
        /** 毛玻璃的底色雾：一层很淡的冷色，纯白页面上也能看出玻璃本身有颜色。 */
        private val frostTint: Int? = null,
        /** 磨砂颗粒：细密的噪点，让表面不是一块光滑塑料。 */
        private val grain: Boolean = false
    ) : Drawable() {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val clip = Path()
        private val shaders = ArrayList<Shader>()
        private var sheen: Shader? = null
        private var sinkShader: Shader? = null
        private var baseShader: Shader? = null
        private var builtW = -1
        private var builtH = -1

        private fun rebuild(w: Int, h: Int) {
            builtW = w
            builtH = h
            rect.set(0f, 0f, w.toFloat(), h.toFloat())
            clip.reset()
            // addRoundRect 要求 8 个半径（四角各 x/y），少一个就抛 ArrayIndexOutOfBounds
            val radii = if (roundAll) {
                floatArrayOf(
                    cornerPx, cornerPx, cornerPx, cornerPx,
                    cornerPx, cornerPx, cornerPx, cornerPx
                )
            } else {
                floatArrayOf(cornerPx, cornerPx, cornerPx, cornerPx, 0f, 0f, 0f, 0f)
            }
            clip.addRoundRect(rect, radii, Path.Direction.CW)

            shaders.clear()
            val reach = max(w, h).toFloat()
            spots.forEach { s ->
                shaders += RadialGradient(
                    w * s.fx,
                    h * s.fy,
                    reach * s.fr,
                    intArrayOf(s.color, Color.TRANSPARENT),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            sheen = LinearGradient(
                0f, 0f, 0f, h * 0.42f,
                0x1FFFFFFF, 0x00FFFFFF,
                Shader.TileMode.CLAMP
            )
            // 底部再压厚一点：越靠近拇指区，玻璃越实，字越不容易被底下的内容吃掉
            sinkShader = if (sink) {
                LinearGradient(
                    0f, h * 0.32f, 0f, h.toFloat(),
                    Color.TRANSPARENT, base,
                    Shader.TileMode.CLAMP
                )
            } else null

            baseShader = topBase?.let {
                LinearGradient(
                    0f, 0f, 0f, h.toFloat(),
                    it, base,
                    Shader.TileMode.CLAMP
                )
            }
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            if (b.width() != builtW || b.height() != builtH) rebuild(b.width(), b.height())

            canvas.save()
            canvas.translate(b.left.toFloat(), b.top.toFloat())
            canvas.clipPath(clip)
            canvas.save()

            paint.shader = null
            paint.color = base
            if (baseShader != null) {
                paint.shader = baseShader
            }
            canvas.drawRect(rect, paint)

            shaders.forEach {
                paint.shader = it
                canvas.drawRect(rect, paint)
            }

            paint.shader = sheen
            canvas.drawRect(rect, paint)

            sinkShader?.let {
                paint.shader = it
                canvas.drawRect(rect, paint)
            }
            // 雾色 + 颗粒：毛玻璃自己的质感，和底下是什么无关
            frostTint?.let {
                paint.shader = null
                paint.color = it
                canvas.drawRect(rect, paint)
            }
            if (grain) {
                paint.shader = grainShader
                canvas.drawRect(rect, paint)
            }
            paint.shader = null
            // 内侧暗边：画在裁剪里所以只剩朝内的一半，像玻璃的边有厚度
            innerShade?.let {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(3f)
                paint.color = it
                canvas.drawPath(clip, paint)
                paint.style = Paint.Style.FILL
            }
            // 亮边要压在裁剪之外画，否则只剩半像素
            canvas.restore()

            rim?.let {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = rimWidthPx
                paint.color = it
                canvas.drawPath(clip, paint)
                paint.style = Paint.Style.FILL
            }

            canvas.restore()
        }

        override fun setAlpha(alpha: Int) = Unit

        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    // endregion
}





