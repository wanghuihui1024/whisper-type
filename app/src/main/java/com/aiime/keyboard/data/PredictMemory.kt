package com.aiime.keyboard.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * 记忆用户的联想选择习惯。
 *
 * 用户点某个联想候选上屏后，记录「前文 key → 选中的词 → 次数」。
 * 下次同一前文联想时，用户选过的词排到最前面（次数越多越靠前）。
 *
 * 用 JSON 存到 SharedPreferences，限制总量防止无限膨胀。
 */
object PredictMemory {

    private const val MAX_KEYS = 2000      // 最多记忆多少个前文 key
    private const val MAX_PER_KEY = 8      // 每个 key 最多记几个词

    private lateinit var sp: SharedPreferences

    /** 落盘线程：JSON 序列化不占主线程 */
    private val SAVER = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "predict-memory-save").apply { isDaemon = true }
    }

    // key -> 词 -> 次数
    private val cache = HashMap<String, MutableMap<String, Int>>()

    /**
     * 保护 [cache] 的锁。
     *
     * 上屏时 `record()` 在主线程改 map，落盘线程要遍历整张表做快照。
     * 无锁的话会撞 ConcurrentModificationException；而把「快照拷贝」留在主线程做
     * （旧实现 `cache.mapValues { HashMap(it.value) }`）在重度用户身上是
     * 2000 key × 8 词 ≈ 1.6 万个条目的深拷贝，每次上屏都要付一次。
     * 现在改由落盘线程持锁拷贝，主线程只在写入那一瞬间持锁。
     */
    private val lock = Any()

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = SecurePrefs.openWithFallback(
            context, "aiime_predict_memory_enc", "aiime_predict_memory"
        )
        load()
    }

    private fun load() {
        val raw = sp.getString("memory", "{}") ?: "{}"
        synchronized(lock) {
            cache.clear()
            runCatching {
                val obj = JSONObject(raw)
                obj.keys().forEach { key ->
                    val inner = obj.optJSONObject(key) ?: return@forEach
                    val m = HashMap<String, Int>()
                    inner.keys().forEach { w -> m[w] = inner.optInt(w) }
                    if (m.isNotEmpty()) cache[key] = m
                }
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
        // 快照交给落盘线程：主线程上屏那一帧不做任何 O(n) 遍历
        SAVER.execute {
            val snapshot = synchronized(lock) {
                cache.mapValues { HashMap(it.value) }
            }
            runCatching {
                val obj = JSONObject()
                // 只存 top N 个 key，控制体积
                val sortedKeys = snapshot.entries
                    .sortedByDescending { it.value.values.sum() }
                    .take(MAX_KEYS)
                for ((key, m) in sortedKeys) {
                    val inner = JSONObject()
                    m.entries.sortedByDescending { it.value }.take(MAX_PER_KEY)
                        .forEach { inner.put(it.key, it.value) }
                    obj.put(key, inner)
                }
                sp.edit().putString("memory", obj.toString()).apply()
            }
        }
    }

    /** 记录一次选择：前文 [prefix] 后选了 [word]。 */
    fun record(prefix: String, word: String) {
        if (prefix.isBlank() || word.isBlank()) return
        synchronized(lock) {
            val m = cache.getOrPut(prefix) { HashMap() }
            m[word] = (m[word] ?: 0) + 1
        }
        save()
    }

    /**
     * 用户最常用的词（跨所有前文统计），给语音识别当热词用。
     * 自己常打的词就是最该被准确识别的词，比通用词表更有针对性。
     *
     * [minCount] 用来过滤只打过一次的偶发词：热词纠错会改字，
     * 只出现一次的词拿来改反而容易改错，默认只要 1 次（给在线 ASR 当提示词用），
     * 本地纠错那边会传 2。
     */
    fun hotWords(limit: Int = 30, minCount: Int = 1): List<String> {
        if (cache.isEmpty()) return emptyList()
        val counter = HashMap<String, Int>()
        cache.values.forEach { m ->
            m.forEach { (raw, count) ->
                // 联想词可能带前导空格（用户打字时常先敲空格），热词要去掉
                val word = raw.trim()
                if (word.length in 2..8) counter[word] = (counter[word] ?: 0) + count
            }
        }
        return counter.entries
            .filter { it.value >= minCount }
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }

    /**
     * 返回 [prefix] 下用户选过的词（按选择次数降序），最多 [limit] 条。
     * 供 PredictEngine 把用户习惯排在联想候选最前面。
     */
    fun topPicks(prefix: String, limit: Int = 4): List<String> {
        val m = cache[prefix] ?: return emptyList()
        return m.entries.sortedByDescending { it.value }.take(limit).map { it.key }
    }
}
