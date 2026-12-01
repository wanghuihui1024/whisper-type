package com.aiime.keyboard.ai

import android.content.Context
import com.aiime.keyboard.Diag

/**
 * 上屏后联想（predict）：根据刚上屏的词，从本地语料索引里找高频后继词。
 *
 * 数据来源：assets/predict.txt（由 tools/build_predict.py 从 essay.txt 生成），
 * 格式每行「前缀<TAB>词1,词2,词3」。前缀是词的前 1~2 个字。
 *
 * 查法：取上屏文本的最后 2 个字做前缀；查不到再退到最后 1 个字。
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
        Diag.d("predict loaded: ${index.size} prefixes")
    }

    /**
     * 返回联想候选（已去掉与上屏文本重叠的前缀），最多 [limit] 条。
     *
     * 例：上屏「今天」，前缀「今天」命中的词是「今天的/今天是/今天我们」，
     * 但「今天」已上屏，直接显示这些词会重复「今天」，所以只返回剩余部分：
     * 「的/是/我们」。用户点「的」，上屏结果就是「今天的」。
     *
     * 用哪个前缀命中的，就剥哪个前缀，避免单字回退时错位。
     */
    fun suggest(committed: String, limit: Int = 6): List<String> {
        if (committed.isBlank()) return emptyList()
        val text = committed.trim()
        // 优先最后 2 字，退最后 1 字
        val keys = ArrayList<String>(2)
        if (text.length >= 2) keys.add(text.substring(text.length - 2))
        keys.add(text.substring(text.length - 1))
        for (key in keys) {
            val words = index[key] ?: continue
            if (words.isEmpty()) continue
            // 剥离前缀：命中的词都以 key 开头，去掉前 key.length 个字
            val rest = words.mapNotNull { w ->
                if (w.length > key.length) w.substring(key.length) else null
            }.filter { it.isNotBlank() }
            if (rest.isNotEmpty()) return rest.distinct().take(limit)
        }
        return emptyList()
    }
}
