package com.aiime.keyboard.ai

import com.aiime.keyboard.context.ScreenContext
import com.aiime.keyboard.Diag
import com.aiime.keyboard.data.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

object ReplyEngine {

    private const val SYSTEM = "你是一个中文聊天回复助手。你根据屏幕上的聊天记录，替用户写出可以直接发送的回复。" +
        "只输出 JSON 字符串数组，不要任何解释、编号或 Markdown。"

    suspend fun suggest(
        provider: Provider,
        context: ScreenContext?,
        draft: String,
        count: Int,
        tone: String
    ): List<String> = withContext(Dispatchers.IO) {
        if (context == null && draft.isBlank()) {
            throw AiException("还没有读到聊天内容，请先打开聊天界面")
        }
        val prompt = buildString {
            appendLine("当前应用：${context?.appLabel ?: "系统输入框"}")
            val lines = context?.lines.orEmpty()
            if (lines.isNotEmpty()) {
                appendLine("屏幕上的文字（按从上到下的顺序，最后一条通常是最新消息）：")
                lines.forEach { appendLine(it) }
                appendLine()
            }
            if (draft.isNotBlank()) {
                appendLine("用户已经输入但还没发送的内容：$draft")
                appendLine("请顺着这句话补全或改写。")
            }
            if (context?.isChat == true) {
                appendLine("这是聊天界面。最后一条通常是对方发来的消息，需要用户回应。")
                appendLine("先判断对话的语气、关系和话题，再写回复。不要自称 AI。")
            }
            appendLine()
            appendLine("要求：")
            appendLine("1. 输出 $count 条回复，每条不超过 30 个字，口语化，像真人打字。")
            appendLine("2. 语气：$tone。")
            appendLine("3. 各条角度要有区别：直接回应 / 补充信息或推进话题 / 关心或幽默。")
            appendLine("4. 不要复述对方的话，不要出现“建议”“回复”等字样，不要加引号。")
            appendLine("5. 不要编造具体的时间、金额、地址等事实。")
            append("只输出 JSON 数组，例如 [\"好的\",\"我看看\",\"稍等我确认下\"]")
        }
        Diag.d("prompt ${prompt.length} chars: " + prompt.replace("\n", " ⏎ ").take(400))
        val raw = AiClient.chat(provider, SYSTEM, prompt, maxTokens = 500, temperature = 0.85)
        Diag.d("raw: " + raw.take(300))
        parse(raw, count)
    }

    /**
     * 单句改写：给一句话和一条要求，返回改好的句子。
     * 用于「换个说法」和选中文字的 AI 润色。
     */
    suspend fun rewrite(provider: Provider, original: String, instruction: String): String =
        withContext(Dispatchers.IO) {
            val prompt = buildString {
                appendLine("原句：$original")
                appendLine("要求：$instruction")
                appendLine("只输出改写后的一句话，不要解释、不要引号、不要编号。")
                append("保持原意，不要添加原句里没有的事实。")
            }
            AiClient.chat(
                provider,
                "你是中文表达助手，负责在保持原意的前提下改写句子。",
                prompt,
                maxTokens = 160,
                temperature = 0.9
            ).trim().trim('"', '「', '」', '“', '”')
        }

    /**
     * 整段翻译。用于「边说边译」。
     * 只输出译文本身，不要原文、不要解释。
     */
    suspend fun translate(provider: Provider, text: String, target: String): String =
        withContext(Dispatchers.IO) {
            val prompt = buildString {
                appendLine("把下面的内容翻译成$target：")
                appendLine(text)
                appendLine()
                appendLine("要求：只输出译文，保留原意和语气，不要输出原文，不要解释，不要加引号。")
            }
            AiClient.chat(
                provider,
                "你是专业翻译。只输出译文。",
                prompt,
                maxTokens = (text.length * 3 + 80).coerceAtMost(1500),
                temperature = 0.2
            ).trim().trim('"', '“', '”')
        }

    fun parse(raw: String, count: Int): List<String> {
        val text = raw.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```")
            .trim()

        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start >= 0 && end > start) {
            runCatching {
                val arr = JSONArray(text.substring(start, end + 1))
                val items = ArrayList<String>()
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i)
                        .trim()
                        .trim('"', '“', '”', '\'', ' ', '\n')
                    if (item.isNotEmpty()) items.add(item)
                }
                if (items.isNotEmpty()) return items.take(count)
            }
        }

        return text.lineSequence()
            .map { it.replace(Regex("^[\\-\\*•\\d]+[\\.、\\)]?\\s*"), "").trim().trim('"', '“', '”') }
            .filter { it.isNotEmpty() && it.length in 1..60 && !it.startsWith("```") }
            .take(count)
            .toList()
            .ifEmpty { listOf(text.take(40)) }
    }
}
