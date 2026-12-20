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

    /**
     * 用候选推拼音：逐字从读音表里挑读音，要求拼起来的数字码恰好等于整串按键。
     *
     * 多音字不再直接放弃——「太」有 tai/tui 两个读音，旧的 `list.size != 1 -> null`
     * 会让「你好太阳」整串反推失败，编码行直接空白（候选却正常有值）。
     * 现在用数字码当约束逐个挑读音，只有整串完全吻合才返回，否则返回 null，
     * 由调用方回退显示原始数字码。
     */
    fun guess(context: Context, word: String, preeditDigits: String): String? {
        ensureLoaded(context)
        return guessWithReadings(charReadings ?: return null, word, preeditDigits)
    }

    /**
     * 单字读音表（字 → 拼音列表）。热词纠错按读音比对时也用这份表，
     * 所以单独暴露出来，避免再解析一遍 assets。
     */
    fun readings(context: Context): Map<Char, List<String>> {
        ensureLoaded(context)
        return charReadings ?: emptyMap()
    }

    /**
     * 纯逻辑部分：读音表由调用方给，不依赖 Context / assets，便于 JVM 单测。
     */
    internal fun guessWithReadings(
        readings: Map<Char, List<String>>,
        word: String,
        preeditDigits: String
    ): String? {
        if (word.isEmpty()) return null
        val target = preeditDigits.replace(" ", "")
        if (target.isEmpty()) return null

        val picked = arrayOfNulls<String>(word.length)
        // code 始终是 target 的前缀，走不通立刻剪枝，避免多音字组合爆炸
        fun matchAt(i: Int, code: String): Boolean {
            if (!target.startsWith(code)) return false
            if (i == word.length) return code == target
            val list = readings[word[i]] ?: return false
            for (reading in list) {
                val next = code + digitsOf(reading)
                if (target.startsWith(next) && matchAt(i + 1, next)) {
                    picked[i] = reading
                    return true
                }
            }
            return false
        }
        if (!matchAt(0, "")) return null
        // matchAt 成功时每个位置都赋过值，orEmpty 只是兜底防 NPE
        return picked.joinToString(" ") { it.orEmpty() }
    }
}
