package com.aiime.keyboard.theme

import android.graphics.Color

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
    val danger: Int
)

/** 一款皮肤 = 白天配色 + 夜间配色，两者成对出现。 */
data class Skin(
    val id: String,
    val name: String,
    val tagline: String,
    val light: SkinPalette,
    val dark: SkinPalette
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
        danger: String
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
        danger = Color.parseColor(danger)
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

    val ALL: List<Skin> = listOf(DEFAULT, INK, MINT, CLAY)

    fun byId(id: String?): Skin = ALL.firstOrNull { it.id == id } ?: DEFAULT
}
