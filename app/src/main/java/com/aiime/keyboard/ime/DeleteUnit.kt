package com.aiime.keyboard.ime

/**
 * 退格要删「一个字」，不是「一个 char」。
 *
 * [android.view.inputmethod.InputConnection.deleteSurroundingText] 按 UTF-16 单元计数，
 * emoji 是代理对，删一半只会留下半个字符（真机上表现为按一下没反应，得连按两下才干净）。
 * 所以按码点往前数：代理对算 2，肤色 / 变体选择符 / 键帽跟着主字符一起删，
 * 家庭和职业类 ZWJ 组合整串删掉。
 *
 * 纯函数，不碰 UI，方便单测。
 */
object DeleteUnit {

    private const val ZWJ = 0x200D

    /**
     * 光标左侧一个「字」占多少个 UTF-16 单元。
     *
     * @param text 光标左侧的文本（通常取 getTextBeforeCursor(32, 0)）
     * @param fallback 取不到文本或用满时至少返回的单元数，正常传 1
     */
    fun unitsBefore(text: CharSequence?, fallback: Int): Int {
        if (text.isNullOrEmpty()) return fallback
        var i = text.length
        var units = 0
        while (i > 0) {
            // 尾部的修饰符先吃掉（VS16、肤色、键帽、标签字符）
            while (i > 0 && isEmojiModifier(Character.codePointBefore(text, i))) {
                val cp = Character.codePointBefore(text, i)
                val c = Character.charCount(cp)
                i -= c
                units += c
            }
            if (i == 0) break
            val cp = Character.codePointBefore(text, i)
            val c = Character.charCount(cp)
            i -= c
            units += c
            // 「人 + ZWJ + 人」这种连写：继续往前吃一个零宽连接符和它前面的人
            if (i > 0 && Character.codePointBefore(text, i) == ZWJ) {
                i -= 1
                units += 1
                continue
            }
            break
        }
        return units.coerceAtLeast(fallback)
    }

    private fun isEmojiModifier(cp: Int): Boolean =
        cp == 0x20E3 ||                       // 键帽组合符
            cp in 0xFE00..0xFE0F ||           // 变体选择符（❤️ 这类）
            cp in 0x1F3FB..0x1F3FF ||         // 肤色
            cp in 0xE0020..0xE007F           // 旗帜的标签字符
}
