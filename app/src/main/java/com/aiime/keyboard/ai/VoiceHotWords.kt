package com.aiime.keyboard.ai

import android.content.Context
import com.aiime.keyboard.rime.PinyinGuess

/**
 * 热词纠错：用「你自己常打的词」把语音识别里的同音错字掰回来。
 *
 * 语音识别错得多半是同音字（说「充电宝」识别成「充电报」、「项目部」识别成「项目不」），
 * 而这些词恰恰是打字记忆里频率最高的——把 [PredictMemory.hotWords] 当词表，
 * 在识别结果里做一次「整词同音替换」即可，零网络、零额外模型。
 *
 * 判定故意定得很死：只有整词每个字都能对上读音（多音字任一读音对上即可）才替换，
 * 且完全不改动长度和位置一致的原词。宁可漏改，也不要把本来正确的词改错。
 */
object VoiceHotWords {

    /** 热词最长 8 个字，和 PredictMemory.hotWords 的长度过滤保持一致 */
    private const val MAX_WORD_LEN = 8

    fun correct(context: Context, text: String, hotWords: List<String>): String {
        if (text.isBlank() || hotWords.isEmpty()) return text
        val readings = PinyinGuess.readings(context)
        if (readings.isEmpty()) return text

        // 只留汉字热词，并按长度降序，保证长词优先命中（「充电宝」先于「充电」）
        val wordSet = hotWords.mapTo(HashSet()) { it.trim() }
        val words = hotWords
            .asSequence()
            .map { it.trim() }
            .filter { it.length in 2..MAX_WORD_LEN && it.all { c -> readings.containsKey(c) } }
            .distinct()
            .sortedByDescending { it.length }
            .toList()
        if (words.isEmpty()) return text

        val chars = text.toCharArray()
        val out = StringBuilder(chars.size)
        var i = 0
        while (i < chars.size) {
            var matched: String? = null
            var matchedLen = 0
            val maxLen = minOf(MAX_WORD_LEN, chars.size - i)
            for (len in maxLen downTo 2) {
                val span = String(chars, i, len)
                // 识别结果本身就是自己常用的词：说明它多半是对的，不要拿同音词去改它。
                // 例：热词里有「公私」时，不能把「我们公司楼下见」改成「公私楼下见」。
                if (span in wordSet) continue
                val spanReadings = readingsOf(span, readings) ?: continue
                val hit = words.firstOrNull { w ->
                    w.length == len && w != span && samePinyin(w, spanReadings, readings)
                }
                if (hit != null) {
                    matched = hit
                    matchedLen = len
                    break
                }
            }
            if (matched != null) {
                out.append(matched)
                i += matchedLen
            } else {
                out.append(chars[i])
                i++
            }
        }
        return out.toString()
    }

    /** 逐字读音集合；遇到读音表里没有的字符（标点、英文、数字）就放弃这一段 */
    private fun readingsOf(span: String, table: Map<Char, List<String>>): List<Set<String>>? {
        val list = ArrayList<Set<String>>(span.length)
        for (c in span) {
            val rs = table[c] ?: return null
            if (rs.isEmpty()) return null
            list.add(rs.mapTo(HashSet()) { toneless(it) })
        }
        return list
    }

    private fun samePinyin(word: String, spanReadings: List<Set<String>>, table: Map<Char, List<String>>): Boolean {
        for ((idx, c) in word.withIndex()) {
            val rs = table[c] ?: return false
            if (rs.none { toneless(it) in spanReadings[idx] }) return false
        }
        return true
    }

    /** 词库里的读音可能带声调数字（zhong1），比对时统一去掉 */
    private fun toneless(pinyin: String): String {
        val sb = StringBuilder(pinyin.length)
        for (c in pinyin) {
            if (c !in '0'..'9') sb.append(c.lowercaseChar())
        }
        return sb.toString()
    }
}
