package com.aiime.keyboard.ui

import androidx.annotation.StringRes
import com.aiime.keyboard.R

/**
 * 按键音色目录。新增音色只需三步：
 *  1. 往 res/raw 丢一个短 WAV（建议 ≤40ms、单声道、16bit，峰值留 -6dB 余量；
 *     打字机这种靠余韵的音色可以到 200ms，播放时会自然叠在后面的键上）；
 *  2. 在 ALL 里加一项；
 *  3. 在 strings.xml 补 label / sub 两条文案。
 * SoundPool 启动时把 ALL 全部预加载，切换音色零延迟。
 */
object KeySounds {

    const val DEFAULT = "default"
    const val MAHJONG = "mahjong"
    const val BLUE = "blue"
    const val RED = "red"
    const val BROWN = "brown"
    const val BLACK = "black"
    const val TOPRE = "topre"
    const val SILVER = "silver"
    const val SILENT_RED = "silent_red"
    const val TYPEWRITER = "typewriter"
    const val MEMBRANE = "membrane"

    data class Sound(
        val id: String,
        @StringRes val labelRes: Int,
        @StringRes val subRes: Int,
        val rawRes: Int
    )

    /** 展示顺序即列表顺序：默认 → 麻将 → 各轴。 */
    val ALL = listOf(
        Sound(DEFAULT, R.string.sound_default, R.string.sound_default_sub, R.raw.key_click),
        Sound(MAHJONG, R.string.sound_mahjong, R.string.sound_mahjong_sub, R.raw.key_mahjong),
        Sound(BLUE, R.string.sound_blue, R.string.sound_blue_sub, R.raw.key_blue),
        Sound(RED, R.string.sound_red, R.string.sound_red_sub, R.raw.key_red),
        Sound(BROWN, R.string.sound_brown, R.string.sound_brown_sub, R.raw.key_brown),
        Sound(BLACK, R.string.sound_black, R.string.sound_black_sub, R.raw.key_black),
        Sound(TOPRE, R.string.sound_topre, R.string.sound_topre_sub, R.raw.key_topre),
        Sound(SILVER, R.string.sound_silver, R.string.sound_silver_sub, R.raw.key_silver),
        Sound(SILENT_RED, R.string.sound_silent_red, R.string.sound_silent_red_sub, R.raw.key_silent_red),
        Sound(TYPEWRITER, R.string.sound_typewriter, R.string.sound_typewriter_sub, R.raw.key_typewriter),
        Sound(MEMBRANE, R.string.sound_membrane, R.string.sound_membrane_sub, R.raw.key_membrane)
    )

    /** 存档里读到不认识的 id（老版本/手改）时退回默认，不让播放直接哑掉。 */
    fun find(id: String): Sound = ALL.firstOrNull { it.id == id } ?: ALL.first()
}
