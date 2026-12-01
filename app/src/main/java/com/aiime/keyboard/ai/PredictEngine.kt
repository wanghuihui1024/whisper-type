package com.aiime.keyboard.ai

import android.content.Context
import com.aiime.keyboard.Diag
import com.aiime.keyboard.data.PredictMemory

/**
 * 上屏后联想（predict）：根据刚上屏的词，从本地语料索引里找高频后继词。
 *
 * 数据来源：assets/predict.txt（由 tools/build_predict.py 从 rime-ice 词库生成），
 * 格式每行「前2字key<TAB>剩余1,剩余2,剩余3」。
 * 索引里的 value 已经是「剥离前缀后的剩余部分」，直接展示即可。
 *
 * 用户习惯：PredictMemory 记录用户选过的词，查询时排在最前面。
 */
object PredictEngine {

    private val index = HashMap<String, List<String>>()
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val text = context.assets.open("predict.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }
            text.lineSequence().forEach { line ->
                val idx = line.indexOf('\t')
                if (idx <= 0) return@forEach
                val prefix = line.substring(0, idx)
                val words = line.substring(idx + 1).split(',').filter { it.isNotBlank() }
                if (words.isNotEmpty()) index[prefix] = words
            }
        }.onFailure { Diag.e("predict load failed", it) }
        Diag.d("predict loaded: ${index.size} keys")
    }

    /** 返回联想候选（已是剩余部分），用户选过的词排最前，最多 [limit] 条。 */
    fun suggest(committed: String, limit: Int = 6): List<String> {
        if (committed.isBlank()) return emptyList()
        val text = committed.trim()
        // 优先最后 2 字，退最后 1 字
        val keys = ArrayList<String>(2)
        if (text.length >= 2) keys.add(text.substring(text.length - 2))
        keys.add(text.substring(text.length - 1))
        for (key in keys) {
            val base = index[key] ?: continue
            if (base.isEmpty()) continue

            // 用户习惯排最前，其余保持语料顺序
            val picked = PredictMemory.topPicks(key, limit)
            val merged = ArrayList<String>(picked)
            for (w in base) {
                if (merged.size >= limit) break
                if (w !in merged) merged.add(w)
            }
            if (merged.isNotEmpty()) return merged
        }
        return emptyList()
    }

    /**
     * 记录一次用户选择：前文 [committed] 后选了 [word]。
     * 前缀 key 用与 suggest 相同的「最后 2 字」规则。
     */
    fun record(committed: String, word: String) {
        if (committed.isBlank() || word.isBlank()) return
        val text = committed.trim()
        val key = if (text.length >= 2) text.substring(text.length - 2) else text
        PredictMemory.record(key, word)
    }
}
