package com.aiime.keyboard.ai

import android.content.Context
import com.aiime.keyboard.Diag

/**
 * 上屏后联想（predict）：根据刚上屏的词，从本地语料索引里找高频后继词。
 *
 * 数据来源：assets/predict.txt（由 tools/build_predict.py 从 rime-ice 词库生成），
 * 格式每行「前2字key<TAB>剩余1,剩余2,剩余3」。
 * 索引里的 value 已经是「剥离前缀后的剩余部分」，直接展示即可。
 *
 * 例：上屏「今天」，key「今天」命中「晚上,下午,天气」，
 * 直接显示这些，点「天气」上屏结果就是「今天天气」。
 *
 * 查法：取上屏文本的最后 2 个字做 key；查不到退到最后 1 个字。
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

    /** 返回联想候选（已是剩余部分，无需再剥前缀），最多 [limit] 条。 */
    fun suggest(committed: String, limit: Int = 6): List<String> {
        if (committed.isBlank()) return emptyList()
        val text = committed.trim()
        // 优先最后 2 字，退最后 1 字
        val keys = ArrayList<String>(2)
        if (text.length >= 2) keys.add(text.substring(text.length - 2))
        keys.add(text.substring(text.length - 1))
        for (key in keys) {
            val words = index[key] ?: continue
            if (words.isNotEmpty()) return words.distinct().take(limit)
        }
        return emptyList()
    }
}
