package com.aiime.keyboard.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * 记住「同一个编码下用户点了哪个候选」，下次同编码把这个词排到第一位。
 *
 * 为什么不靠 librime 自带的用户词典学习：本项目的词库是手工加权过的（品牌词抬到 1e9），
 * 用户词典每次上屏只加几十的权重，永远追不上词库里的大权重，所以选过的字不会浮上来。
 * 排序只能由界面层自己做。
 *
 * key = 方案 + 编码（preedit），value = 词 -> 选择次数。
 * 次数多的在前，同次数按最近选择在前（LinkedHashMap 重插实现）。
 */
object CandidateMemory {

    private const val MAX_KEYS = 2000      // 最多记忆多少个编码
    private const val MAX_PER_KEY = 12     // 每个编码最多记几个词

    private lateinit var sp: SharedPreferences

    /** 落盘线程：JSON 序列化不占主线程 */
    private val SAVER = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "cand-memory-save").apply { isDaemon = true }
    }

    // schema|code -> (词 -> 次数)，内部顺序 = 旧的在前、最近选的在后
    private val cache = HashMap<String, LinkedHashMap<String, Int>>()

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = SecurePrefs.openWithFallback(
            context, "aiime_candidate_memory_enc", "aiime_candidate_memory"
        )
        load()
        loadBlocked()
    }

    private fun keyOf(schema: String, code: String): String = "$schema|$code"

    private fun load() {
        cache.clear()
        val raw = sp.getString("memory", "{}") ?: "{}"
        runCatching {
            val obj = JSONObject(raw)
            obj.keys().forEach { key ->
                val inner = obj.optJSONObject(key) ?: return@forEach
                val m = LinkedHashMap<String, Int>()
                // JSONObject 不保证顺序，这里按次数升序灌进来，至少有稳定的初始顺序
                val pairs = ArrayList<Pair<String, Int>>()
                val keys = inner.keys()
                while (keys.hasNext()) {
                    val w = keys.next()
                    pairs += w to inner.optInt(w)
                }
                pairs.sortedBy { it.second }.forEach { (w, n) -> m[w] = n }
                if (m.isNotEmpty()) cache[key] = m
            }
        }
    }

    /** 导出学习数据（整体 JSON 字符串），用于换机备份 */
    fun exportRaw(): String = if (::sp.isInitialized) sp.getString("memory", "{}") ?: "{}" else "{}"

    /** 覆盖导入学习数据并重载 */
    fun importRaw(raw: String) {
        if (!::sp.isInitialized) return
        sp.edit().putString("memory", raw).apply()
        load()
    }

    private fun save() {
        if (!::sp.isInitialized) return
        // 序列化放到后台：最多 2000 个编码 × 12 个词，在主线程上拼 JSON
        // 正好卡在「点了候选该立刻上屏」的那一帧。这里做快照后在单线程里写。
        val snapshot = cache.mapValues { LinkedHashMap(it.value) }
        SAVER.execute {
            runCatching {
                val obj = JSONObject()
                snapshot.entries
                    .sortedByDescending { e -> e.value.values.sum() }
                    .take(MAX_KEYS)
                    .forEach { (key, m) ->
                        val inner = JSONObject()
                        m.entries.sortedByDescending { it.value }.take(MAX_PER_KEY)
                            .forEach { inner.put(it.key, it.value) }
                        obj.put(key, inner)
                    }
                sp.edit().putString("memory", obj.toString()).apply()
            }
        }
    }

    /** 记录一次选择：编码 [code] 下选了 [word]。 */
    fun remember(schema: String, code: String, word: String) {
        if (code.isBlank() || word.isBlank()) return
        val m = cache.getOrPut(keyOf(schema, code)) { LinkedHashMap() }
        // 先删再插，等于把它挪到队尾，用来表达「最近选过」
        val n = (m.remove(word) ?: 0) + 1
        m[word] = n
        save()
    }

    /** 该编码下用户选过的词：次数多的在前，同次数最近选的在前，最多 [limit] 条。 */
    fun picks(schema: String, code: String, limit: Int = 6): List<String> {
        if (code.isBlank()) return emptyList()
        val m = cache[keyOf(schema, code)] ?: return emptyList()
        if (m.isEmpty()) return emptyList()
        // reversed 让「最近」在前，随后稳定排序按次数降序，次数相同就保持最近优先
        return m.entries.reversed()
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }

    // region 候选屏蔽（长按候选「不再推荐」）

    /** schema|code -> 被屏蔽的词。和选择记忆分开存，用户清空学习记录时不至于连屏蔽一起忘了。 */
    private val blocked = HashMap<String, MutableSet<String>>()

    private fun loadBlocked() {
        blocked.clear()
        if (!::sp.isInitialized) return
        runCatching {
            val obj = JSONObject(sp.getString("blocked", "{}") ?: "{}")
            obj.keys().forEach { key ->
                val arr = obj.optJSONArray(key) ?: return@forEach
                val set = LinkedHashSet<String>()
                for (i in 0 until arr.length()) set.add(arr.optString(i))
                if (set.isNotEmpty()) blocked[key] = set
            }
        }
    }

    private fun saveBlocked() {
        if (!::sp.isInitialized) return
        val snapshot = blocked.mapValues { LinkedHashSet(it.value) }
        SAVER.execute {
            runCatching {
                val obj = JSONObject()
                snapshot.forEach { (key, set) ->
                    val arr = org.json.JSONArray()
                    set.forEach { arr.put(it) }
                    obj.put(key, arr)
                }
                sp.edit().putString("blocked", obj.toString()).apply()
            }
        }
    }

    /** 这个词在这个编码下被用户长按删掉过：候选里不再出现。 */
    fun isBlocked(schema: String, code: String, word: String): Boolean {
        if (code.isBlank() || word.isBlank()) return false
        return blocked[keyOf(schema, code)]?.contains(word) == true
    }

    /**
     * 长按候选「不再推荐」：把这个词从该编码下屏蔽掉，同时清掉它的选择次数，
     * 否则下次排序又会把它顶到第一。
     */
    fun block(schema: String, code: String, word: String) {
        if (code.isBlank() || word.isBlank()) return
        blocked.getOrPut(keyOf(schema, code)) { LinkedHashSet() }.add(word)
        cache[keyOf(schema, code)]?.remove(word)
        saveBlocked()
        save()
    }

    /** 恢复所有屏蔽词（设置里「恢复候选」用）。 */
    fun clearBlocked() {
        blocked.clear()
        saveBlocked()
    }
}
