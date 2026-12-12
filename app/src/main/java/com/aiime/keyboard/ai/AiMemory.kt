package com.aiime.keyboard.ai

import com.aiime.keyboard.data.Prefs
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一条对话记录。role 取值 user / assistant。
 *
 * [images] 是 base64 data URL，只用于「本轮提问」：视觉请求发完即弃，
 * 不写进 SharedPreferences——一张图转成 base64 就几百 KB，塞进记忆会
 * 直接把后续每轮请求的 token 和延迟撑爆。历史记忆只保留文字。
 */
data class AiTurn(
    val role: String,
    val content: String,
    val images: List<String> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().put("role", role).put("content", content)

    companion object {
        fun fromJson(o: JSONObject): AiTurn =
            AiTurn(o.optString("role"), o.optString("content"))
    }
}

/**
 * 「问一下 AI」的多轮对话记忆。
 *
 * 为什么需要：输入法里追问是高频场景——先问「赵本山最近的歌」，
 * 再问「是他最近唱的歌」。不带历史的话，第二句对模型就是无主孤句，
 * 只能回答「他是哪位歌手」。
 *
 * 设计约束：
 * - **轻量**。只存纯文本问答对，JSON 放 SharedPreferences，
 *   不引数据库、不起后台线程；单次读写 < 4KB，主线程直接调。
 * - **有上限**。轮数、单条长度、总长度三重截断，防止长对话把
 *   输入 token 和延迟撑爆（输入法场景首字延迟是硬指标）。
 * - **会过期**。30 分钟无互动视为新会话，记忆作废——
 *   半小时前问的天气不该影响现在写的消息。
 */
object AiMemory {

    /** 超过 30 分钟没有任何互动，下一轮提问时记忆作废。 */
    const val EXPIRE_MS = 30 * 60 * 1000L

    /** 最多保留 12 条（约 6 轮问答）。 */
    private const val MAX_TURNS = 12

    /** 单条最长 800 字，超长保留首尾各 400 字（指代关系多在开头和结尾）。 */
    private const val MAX_MSG_CHARS = 800

    /** 所有历史合计不超过 4000 字，从最旧的开始丢。 */
    private const val MAX_TOTAL_CHARS = 4000

    /**
     * 取当前有效记忆；已过期则清空并返回空表。
     * 每次现读现用，不缓存，避免 IME 进程重启后拿到脏状态。
     */
    fun snapshot(): List<AiTurn> {
        val at = Prefs.chatMemoryAt
        if (at > 0 && System.currentTimeMillis() - at > EXPIRE_MS) {
            clear()
            return emptyList()
        }
        return parse(Prefs.chatMemoryRaw)
    }

    /** 记一轮问答（调用方在拿到完整回答后调用；思考过程不入库）。 */
    fun add(role: String, content: String) {
        val text = content.trim()
        if (text.isEmpty()) return
        val list = snapshot().toMutableList()
        list.add(AiTurn(role, clip(text)))
        save(trim(list))
    }

    /** 手动开新对话：清掉历史，时间戳归零。 */
    fun clear() {
        Prefs.chatMemoryRaw = ""
        Prefs.chatMemoryAt = 0L
    }

    /** 记忆里的提问轮数，UI 显示「已记住前 N 轮」用。 */
    fun userTurns(): Int = snapshot().count { it.role == "user" }

    private fun parse(raw: String): List<AiTurn> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { AiTurn.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    private fun save(list: List<AiTurn>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        Prefs.chatMemoryRaw = arr.toString()
        Prefs.chatMemoryAt = System.currentTimeMillis()
    }

    /** 单条超长时保头保尾：结论和指代往往落在两端，中间复述可以丢。 */
    private fun clip(text: String): String {
        if (text.length <= MAX_MSG_CHARS) return text
        val half = MAX_MSG_CHARS / 2
        return text.take(half) + "\n……\n" + text.takeLast(half)
    }

    private fun trim(list: List<AiTurn>): List<AiTurn> {
        var out = list
        while (out.sumOf { it.content.length } > MAX_TOTAL_CHARS && out.size > 2) {
            out = out.drop(1)
        }
        return if (out.size > MAX_TURNS) out.takeLast(MAX_TURNS) else out
    }
}