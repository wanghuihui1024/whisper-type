package com.aiime.keyboard.theme

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable

/**
 * 代码里现画的键盘背景。
 *
 * 之前这些都放在 res/drawable 的 shape 里、颜色写死成 @color/xxx，
 * 只能跟着系统深浅色走。皮肤要能做到「同一台机器上任意配色」，
 * 所以改成按 [SkinPalette] 现画一份，换皮肤只要重新构建视图。
 */
object SkinDrawables {

    private fun dp(value: Float): Float = value * SkinManager.density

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

    private fun ripple(p: SkinPalette, content: Drawable): Drawable =
        RippleDrawable(ColorStateList.valueOf(p.ripple), content, null)

    /** 键盘底板：顶部两个大圆角，和手机输入法常见形态一致。 */
    fun keyboardBg(p: SkinPalette): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(p.surface)
        cornerRadii = floatArrayOf(dp(20f), dp(20f), dp(20f), dp(20f), 0f, 0f, 0f, 0f)
    }

    /** 普通键 */
    fun key(p: SkinPalette): Drawable = ripple(p, body(p.keyBg, 9f))

    /** 主操作键（回车 / 发送），用强调色填充 */
    fun keyAccent(p: SkinPalette): Drawable = ripple(p, body(p.accent, 9f))

    /** 胶囊：选中态、小标签的背景 */
    fun pillSoft(p: SkinPalette): Drawable = ripple(p, body(p.surfaceVariant, 999f))

    fun pillAccent(p: SkinPalette): Drawable = ripple(p, body(p.accentSoft, 999f))

    /** 回复卡片 */
    fun chip(p: SkinPalette): Drawable = ripple(p, body(p.surfaceVariant, 14f, p.stroke))

    /** 可点击的卡片（带描边） */
    fun cardClick(p: SkinPalette): Drawable = ripple(p, body(p.surface, 18f, p.stroke))

    /** 输入框 / 手写板这类凹陷区域 */
    fun field(p: SkinPalette): Drawable = body(p.surfaceVariant, 12f, p.stroke)

    fun card(p: SkinPalette): Drawable = body(p.surface, 18f, p.stroke)

    /** 手写按钮的选中态 */
    fun hwActive(p: SkinPalette): Drawable = body(p.accentSoft, 8f)

    /** 行选中态（设置页的单选行） */
    fun rowSelected(p: SkinPalette): Drawable = ripple(p, body(p.accentSoft, 14f))

    fun dot(p: SkinPalette): Drawable = body(p.success, 0f, oval = true)

    /**
     * 只有描边、不填色的小胶囊。
     * 「生成回复」是进 AI 模式的入口，得有个边界感，但又不能像主操作那样占满色块，
     * 所以描边取强调色的 30%，在深色皮肤上也看得见。
     */
    fun ghostOutline(p: SkinPalette): Drawable =
        ripple(p, body(Color.TRANSPARENT, 8f, (p.accent and 0x00FFFFFF) or 0x4D000000))

    fun tag(p: SkinPalette): Drawable = body(p.accentSoft, 6f)

    /** 引导气泡（含上方小三角）：「工具」入口一次性的提示，压在键位上要有边界感 */
    fun hintBubble(p: SkinPalette): Drawable = body(p.accentSoft, 10f, p.stroke)

    fun primaryButton(p: SkinPalette): Drawable = ripple(p, body(p.accent, 14f))
}
