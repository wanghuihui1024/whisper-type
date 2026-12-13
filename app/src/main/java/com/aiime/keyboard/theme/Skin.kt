package com.aiime.keyboard.theme

import android.graphics.Color

/**
 * 玻璃皮肤的两种做法：
 * - [FLOW]  雾面玻璃 + 流动光斑（底板自己发光，不依赖底下内容）
 * - [CLEAR] 近乎无色的透明玻璃（底板让出透明度，直接看见下面的应用）
 */
enum class GlassStyle { NONE, FLOW, CLEAR }

/**
 * 一套皮肤在某个明暗模式下的完整取色表。
 * 键盘与内嵌面板只从这里取色，不再直接读 R.color.*，
 * 这样换皮肤不需要重装资源、也不用管系统当前的深浅色配置。
 */
data class SkinPalette(
    val surface: Int,
    val surfaceVariant: Int,
    val keyBg: Int,
    val onSurface: Int,
    val muted: Int,
    val stroke: Int,
    val accent: Int,
    val onAccent: Int,
    val accentSoft: Int,
    val ripple: Int,
    val success: Int,
    val danger: Int,
    /**
     * 玻璃质感：底板不是一块纯色，而是半透明玻璃层，
     * 键帽也是半透明白而不是实心块。由 [SkinDrawables] 按需现画。
     */
    val glass: GlassStyle = GlassStyle.NONE
)

/** 一款皮肤 = 白天配色 + 夜间配色，两者成对出现。 */
data class Skin(
    val id: String,
    val name: String,
    val tagline: String,
    val light: SkinPalette,
    val dark: SkinPalette,
    /** 所属皮肤组（如「液态玻璃」）：非空时在皮肤选择器里归到同一组下当子皮肤。 */
    val family: String? = null
) {
    fun palette(night: Boolean): SkinPalette = if (night) dark else light
}

object Skins {

    private fun pal(
        surface: String,
        surfaceVariant: String,
        keyBg: String,
        onSurface: String,
        muted: String,
        stroke: String,
        accent: String,
        onAccent: String,
        accentSoft: String,
        ripple: String,
        success: String,
        danger: String,
        glass: GlassStyle = GlassStyle.NONE
    ) = SkinPalette(
        surface = Color.parseColor(surface),
        surfaceVariant = Color.parseColor(surfaceVariant),
        keyBg = Color.parseColor(keyBg),
        onSurface = Color.parseColor(onSurface),
        muted = Color.parseColor(muted),
        stroke = Color.parseColor(stroke),
        accent = Color.parseColor(accent),
        onAccent = Color.parseColor(onAccent),
        accentSoft = Color.parseColor(accentSoft),
        ripple = Color.parseColor(ripple),
        success = Color.parseColor(success),
        danger = Color.parseColor(danger),
        glass = glass
    )

    /** 默认：和 1.0 老版本一模一样，老用户升级不会有落差。 */
    val DEFAULT = Skin(
        id = "default",
        name = "晴空",
        tagline = "白底 + 标准蓝，最接近系统自带键盘",
        light = pal(
            "#FFFFFF", "#F4F5F7", "#F6F7F9", "#14161A", "#8B909A", "#E8EAEE",
            "#2F6BFF", "#FFFFFF", "#EDF2FF", "#1A000000", "#12A06A", "#E5484D"
        ),
        dark = pal(
            "#121417", "#1A1D22", "#1B1E23", "#F2F3F5", "#9BA1AB", "#2A2E35",
            "#7C9BFF", "#0B1020", "#1B2438", "#26FFFFFF", "#3AD29F", "#FF6B6B"
        )
    )

    /** 墨玉：暖纸白 + 琥珀强调色，深色档接近纯灰黑，适合长时间码字。 */
    val INK = Skin(
        id = "ink",
        name = "墨玉",
        tagline = "纸感暖白 + 琥珀色，夜里不刺眼",
        light = pal(
            "#FBFAF7", "#F3F0EA", "#F4F1EB", "#1B1915", "#8C8578", "#E7E1D6",
            "#B07A34", "#FFFFFF", "#F6EBDA", "#1A000000", "#2E8B62", "#C7443F"
        ),
        dark = pal(
            "#141311", "#1C1A16", "#1E1B17", "#F1EDE4", "#9D9689", "#2C2823",
            "#D8A45F", "#1A1205", "#2B2318", "#26FFFFFF", "#4CBB8A", "#E5695F"
        )
    )

    /** 青竹：低饱和绿，偏「专注」气质。 */
    val MINT = Skin(
        id = "mint",
        name = "青竹",
        tagline = "淡青绿 + 墨绿强调，清爽耐看",
        light = pal(
            "#F4FBF7", "#E9F5EE", "#EBF7F1", "#12241B", "#7C968A", "#DCEFE4",
            "#0F9E70", "#FFFFFF", "#DDF4E8", "#1A000000", "#0F9E70", "#D9534F"
        ),
        dark = pal(
            "#0F1714", "#141F1A", "#16231D", "#E7F3EC", "#8FA79B", "#223229",
            "#45D6A3", "#06130D", "#152E21", "#26FFFFFF", "#45D6A3", "#FF7A70"
        )
    )

    /** 暖沙：米色 + 陶土橙，类「纸笔」风格。 */
    val CLAY = Skin(
        id = "clay",
        name = "暖沙",
        tagline = "米色底 + 陶土橙，像便签纸",
        light = pal(
            "#FEFBF7", "#F7F1EA", "#F6F0E8", "#241C16", "#9A8878", "#EDE3D7",
            "#D9714E", "#FFFFFF", "#FBEBE2", "#1A000000", "#2F9E6A", "#C7473F"
        ),
        dark = pal(
            "#16120F", "#1E1915", "#241D18", "#F2E9E1", "#A79184", "#2E2620",
            "#E89A73", "#201009", "#2C1D16", "#26FFFFFF", "#45C08A", "#F2705F"
        )
    )

    /**
     * 液态玻璃 · 流光：底板是一层雾面玻璃，底下透出缓慢流动的蓝紫光斑；
     * 键帽是半透明白 + 顶缘高光，按键像隔着玻璃按下去。
     * 白天偏「冰蓝汽水」，夜间偏「深空玻璃」，两套都是同一块玻璃的两种光线。
     */
    val GLASS_FLOW = Skin(
        id = "glass_flow",
        name = "流光",
        family = "液态玻璃",
        tagline = "雾面玻璃 + 流动光斑，玻璃自己会发光",
        light = pal(
            "#EDF2FC", "#B8FFFFFF", "#A6FFFFFF", "#11151E", "#5C6879", "#8CFFFFFF",
            "#0A6CFF", "#FFFFFF", "#330A6CFF", "#260A6CFF", "#12A06A", "#E5484D",
            glass = GlassStyle.FLOW
        ),
        dark = pal(
            "#0B101B", "#24FFFFFF", "#1AFFFFFF", "#F3F7FF", "#9AA7BC", "#38FFFFFF",
            "#5AA7FF", "#04101F", "#335AA7FF", "#38FFFFFF", "#3AD29F", "#FF6B6B",
            glass = GlassStyle.FLOW
        )
    )

    /**
     * 液态玻璃 · 透明：照着微信输入法 5.2.0 那个透明版做的——
     * 整块键盘是乳白玻璃，越往上越透（顶部能看见底图的蓝），
     * 键帽接近纯白、几乎不描边，靠底下一层很浅的投影浮起来。
     */
    val GLASS_CLEAR = Skin(
        id = "glass_clear",
        name = "透明",
        family = "液态玻璃",
        tagline = "乳白玻璃，越往上越透，键帽几乎无边框",
        light = pal(
            "#3DF1F4FA", "#30F1F4FC", "#8CFBFCFE", "#0B1015", "#33404D", "#33FFFFFF",
            "#0A84FF", "#FFFFFF", "#2E0A84FF", "#330A84FF", "#12A06A", "#E5484D",
            glass = GlassStyle.CLEAR
        ),
        dark = pal(
            "#3D000000", "#24FFFFFF", "#47FFFFFF", "#F5F8FF", "#D5DDE9", "#33FFFFFF",
            "#5AA9FF", "#04101F", "#3D5AA9FF", "#40FFFFFF", "#3AD29F", "#FF6B6B",
            glass = GlassStyle.CLEAR
        )
    )

    val ALL: List<Skin> = listOf(DEFAULT, INK, MINT, CLAY, GLASS_FLOW, GLASS_CLEAR)

    /** 老版本把液态玻璃存成 "glass"（只有一款），升级后落到「流光」上，别把皮肤丢了。 */
    private val LEGACY_IDS = mapOf("glass" to "glass_flow")

    fun byId(id: String?): Skin {
        val key = id?.let { LEGACY_IDS[it] ?: it }
        return ALL.firstOrNull { it.id == key } ?: DEFAULT
    }

    /** 皮肤组名（按 [Skin.family] 首次出现的顺序），选择器按这个分组渲染。 */
    fun families(): List<String> = ALL.mapNotNull { it.family }.distinct()
}



