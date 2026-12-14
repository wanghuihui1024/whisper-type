package com.aiime.keyboard.ai

import org.json.JSONObject

/** 一行 SSE 数据被消费后的结果：跳过 / 有新内容 / 流结束。 */
internal enum class SseStep { SKIP, DELTA, DONE }

/**
 * 「先想后答」输出切分：把「思考：… 答案：…」拆成（思考, 正文）。
 * 流式帧可能把「答案：」拆到两帧里，所以只在累积后的完整文本上判断。
 */
internal object InlineThink {

    private val ANSWER_SEPS = arrayOf("答案：", "答案:")
    private val HEAD_PREFIXES = arrayOf("思考：", "思考:", "思路：", "思路:", "思考过程：")

    fun split(raw: String): Pair<String, String> {
        for (sep in ANSWER_SEPS) {
            val i = raw.indexOf(sep)
            if (i >= 0) {
                var head = raw.substring(0, i).trim()
                for (p in HEAD_PREFIXES) head = head.removePrefix(p).trim()
                return head to raw.substring(i + sep.length).trimStart()
            }
        }
        // 兜底：模型没按格式给「答案：」，那整段就是正文，顺手去掉残留的前缀
        var body = raw
        for (p in HEAD_PREFIXES) {
            if (body.startsWith(p)) body = body.removePrefix(p).trimStart()
        }
        return "" to body
    }
}

/**
 * OpenAI 兼容 SSE 流的增量解码器：逐行喂进去，累积出「思考全文 + 正文全文」。
 *
 * 抽出来的原因：这段是纯字符串/JSON 处理，却藏在 HTTP 连接里，一旦回归只能靠真机连网复现。
 * 现在可以按帧喂构造数据，覆盖 reasoning/reasoning_content 别名、坏帧、分隔符跨帧这些情况。
 *
 * @param inlineThink true 时模型走「先想后答」提示词，思考与正文要从同一段文本里切开
 */
internal class StreamReader(private val inlineThink: Boolean) {

    private val think = StringBuilder()
    private val content = StringBuilder()

    /** 思考全文（inlineThink 时是从正文里切出来的那一段） */
    fun thinking(): String =
        if (inlineThink) InlineThink.split(content.toString()).first else think.toString()

    /** 正文全文（已切掉思考部分） */
    fun content(): String =
        if (inlineThink) InlineThink.split(content.toString()).second else content.toString()

    /** 最终答案：正文去首尾空白，供调用方判空 */
    fun answer(): String = content().trim()

    /**
     * 消费一行 SSE。
     * 非 data: 行、空 delta、坏 JSON 都返回 [SseStep.SKIP]——流里这类噪声很常见，不能让它们中断输出。
     */
    fun feed(line: String): SseStep {
        if (!line.startsWith("data:")) return SseStep.SKIP
        val payload = line.removePrefix("data:").trim()
        if (payload == "[DONE]") return SseStep.DONE
        val json = runCatching { JSONObject(payload) }.getOrNull() ?: return SseStep.SKIP
        val delta = json.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("delta") ?: return SseStep.SKIP
        val r = delta.optString("reasoning_content").ifEmpty {
            // OpenRouter / 部分中转用 reasoning 而不是 reasoning_content
            delta.optString("reasoning")
        }
        val c = delta.optString("content")
        var changed = false
        if (r.isNotEmpty()) {
            think.append(r)
            changed = true
        }
        if (c.isNotEmpty()) {
            content.append(c)
            changed = true
        }
        return if (changed) SseStep.DELTA else SseStep.SKIP
    }
}
