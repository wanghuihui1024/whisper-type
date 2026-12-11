package com.aiime.keyboard.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 自定义短语：用户存「编码 → 上屏文本」。
 *
 * 为什么不写进 Rime 的 custom_phrase.txt：
 * 那个文件在 shared 目录，ASSET_VERSION 变化时会被整个删掉重建，
 * 用户编辑会丢；而 librime 也没有暴露完整的 deploy 入口。
 * 所以走应用层注入：输入时按编码前缀匹配，命中就插到候选最前面。
 */
data class Phrase(val code: String, val text: String) {

    fun toJson() = JSONObject().apply {
        put("code", code)
        put("text", text)
    }

    companion object {
        fun fromJson(o: JSONObject) = Phrase(
            code = o.optString("code"),
            text = o.optString("text")
        )
    }
}

object PhraseStore {

    /** 最多保留条数，避免候选被一堆短语淹没 */
    private const val MAX = 200

    /**
     * 解析结果缓存：match() 每次按键都会调，原来每次都把整段 JSON 重新解析一遍。
     * 只有 save() 会改内容，在那里一起失效就行。
     */
    private var cache: List<Phrase>? = null

    fun all(): List<Phrase> {
        cache?.let { return it }
        val raw = Prefs.phrasesRaw
        val list = if (raw.isBlank()) {
            emptyList()
        } else {
            runCatching {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i ->
                    Phrase.fromJson(arr.getJSONObject(i)).takeIf { it.code.isNotBlank() && it.text.isNotBlank() }
                }
            }.getOrDefault(emptyList())
        }
        cache = list
        return list
    }

    fun save(list: List<Phrase>) {
        val kept = list.take(MAX)
        val arr = JSONArray()
        kept.forEach { arr.put(it.toJson()) }
        Prefs.phrasesRaw = arr.toString()
        cache = kept
    }

    fun add(code: String, text: String) {
        val c = code.trim().lowercase()
        val t = text.trim()
        if (c.isEmpty() || t.isEmpty()) return
        val list = all().filterNot { it.code == c }.toMutableList()
        list.add(0, Phrase(c, t))
        save(list)
    }

    fun remove(code: String) {
        save(all().filterNot { it.code == code })
    }

    /**
     * 按当前输入匹配短语。
     * 支持三种命中：编码完全相同、编码是已输入内容的前缀（还没打完）、
     * 已输入内容是编码的前缀（输超了，允许作为候选保留）。
     */
    fun match(input: String): List<Phrase> {
        val q = input.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return all().filter { p ->
            p.code == q || p.code.startsWith(q) || q.startsWith(p.code)
        }.take(3)
    }
}
