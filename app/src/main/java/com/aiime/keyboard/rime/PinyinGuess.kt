package com.aiime.keyboard.rime

import android.content.Context

/**
 * 九宫格的「把数字码还原成拼音」。
 *
 * Rime 的 script_translator 不返回候选的拼写（spelling_hints 在 pinyin 方案里无效），
 * 所以这里用词库里的单字读音反推：取首个候选，逐字读音拼起来，再核对数字码是否吻合。
 * 吻合才显示，不吻合就返回空（宁可空着也不显示错误的拼音）。
 */
object PinyinGuess {

    private const val T9 = "22233344455566677778889999"

    private var charReadings: Map<Char, List<String>>? = null

    fun digitsOf(code: String): String {
        val sb = StringBuilder()
        code.forEach { c ->
            if (c in 'a'..'z') sb.append(T9[c - 'a'])
            else if (c != ' ') sb.append(c)
        }
        return sb.toString()
    }

    fun ensureLoaded(context: Context) {
        if (charReadings != null) return
        val map = HashMap<Char, List<String>>()
        runCatching {
            context.assets.open("rime/char_pinyin.txt").bufferedReader().forEachLine { line ->
                if (line.isBlank() || line.startsWith("#")) return@forEachLine
                val parts = line.split('\t')
                if (parts.size < 2) return@forEachLine
                val ch = parts[0].firstOrNull() ?: return@forEachLine
                map[ch] = parts[1].split(',')
            }
        }
        charReadings = map
    }

    /** 用首个候选推拼音；只有整串数字码完全吻合时才返回，否则返回 null。 */
    fun guess(context: Context, word: String, preeditDigits: String): String? {
        ensureLoaded(context)
        val readings = charReadings ?: return null
        if (word.isEmpty()) return null
        val target = preeditDigits.replace(" ", "")
        if (target.isEmpty()) return null

        val syllables = ArrayList<String>(word.length)
        for (ch in word) {
            val list = readings[ch] ?: return null
            if (list.size != 1) return null   // 多音字不猜，避免显示错的
            syllables.add(list[0])
        }
        val code = syllables.joinToString(" ")
        return if (digitsOf(code) == target) code else null
    }
}
