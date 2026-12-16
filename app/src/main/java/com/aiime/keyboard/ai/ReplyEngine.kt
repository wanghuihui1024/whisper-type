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

    /** 屏幕上下文裁剪预算（长聊天保护）：
     *  行数上限 + 单行上限 + 总字符上限，从最旧开始丢，避免长聊天把 prompt 撑爆、
     *  也让模型把注意力集中在最近的对话上。
     */
    private const val MAX_CONTEXT_LINES = 14
    private const val MAX_CONTEXT_CHARS = 2200
    private const val MAX_LINE_CHARS = 400

    suspend fun suggest(
        provider: Provider,
        context: ScreenContext?,
        draft: String,
        count: Int,
        tone: String,
        scene: AppScene = AppScene.OTHER
    ): List<String> = withContext(Dispatchers.IO) {
        if (context == null && draft.isBlank()) {
            throw AiException("还没有读到聊天内容，请先打开聊天界面")
        }
        val prompt = buildString {
            appendLine("当前应用：${context?.appLabel ?: "系统输入框"}")
            val lines = context?.lines.orEmpty()
            val (keptLines, trimmed) = trimContext(lines)
            if (lines.isNotEmpty()) {
                appendLine("屏幕上的文字（按从上到下的顺序，最后一条通常是最新消息）：")
                if (trimmed) appendLine("（聊天记录过长，只保留了最近的 ${keptLines.size} 条）")
                keptLines.forEach { appendLine(it) }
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
            appendLine("1. 输出 $count 条回复，每条不超过 ${ScenePolicy.maxChars(scene)} 个字，像真人打字。")
            appendLine("2. 语气：${ScenePolicy.toneFor(scene, tone)}。")
            appendLine("3. 场景：现在是「${scene.label}」；按这个场景的写法来，不要串味。")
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

    /**
     * 语音整理：把一段口语按档位整理成可上屏的文字。
     *
     * - raw：一个字都不动，只补标点（严格到连口水词都保留）；
     * - standard：补标点 + 改同音错字 + 删「嗯、那个、就是说」这类口水词，不换同义词、不改结构；
     * - tight：在 standard 基础上合并重复、压缩冗余，重组成一句干净的成稿，但不新增信息。
     */
    suspend fun polish(provider: Provider, text: String, level: String): String =
        withContext(Dispatchers.IO) {
            val rule = when (level) {
                "raw" ->
                    "只补标点和断句，一个字都不要改：不删口水词、不改错字、不换同义词、不合并句子。"
                "tight" ->
                    "补标点、改同音错字、删掉「嗯、啊、那个、就是说、然后然后」这类口水词和重复，" +
                        "再把整段重组成一句简洁的成稿。可以合并句子、删冗余，但绝不新增原文没有的信息。"
                else ->
                    "补标点、改同音错字、删掉「嗯、啊、那个、就是说、然后然后」这类口水词。" +
                        "不要换同义词、不要调整句子顺序、不要合并句子，长度要和原文接近。"
            }
            val prompt = buildString {
                appendLine("语音原文：")
                appendLine(text)
                appendLine()
                appendLine("整理规则：$rule")
                appendLine("只输出整理后的文字本身：不要解释、不要引号、不要额外换行。")
            }
            AiClient.chat(
                provider,
                "你是中文语音输入的整理器，只做规则允许的改动。",
                prompt,
                maxTokens = (text.length * 2 + 120).coerceAtMost(1600),
                temperature = 0.05
            ).trim().trim('"', '“', '”')
        }

    /**
     * 语音成稿备选：用户刚说了一句准备发出去的话，给几条更得体的写法。
     *
     * 与 [rewrite] 的区别：这里一次出多条、各条角度不同，用户扫一眼挑一条替换，
     * 适合「说完才发现太冲/太啰嗦」的聊天场景。
     */
    suspend fun alternatives(
        provider: Provider,
        text: String,
        scene: AppScene,
        count: Int
    ): List<String> = withContext(Dispatchers.IO) {
        val prompt = buildString {
            appendLine("用户刚说出一句话，准备发在「${scene.label}」场景里：")
            appendLine(text)
            appendLine()
            appendLine("请给出 $count 条更得体的说法，要求：")
            appendLine("1. 每条不超过 ${ScenePolicy.maxChars(scene)} 个字，语气：${ScenePolicy.toneFor(scene, "自然")}")
            appendLine("2. 各条角度要有区别：更简洁 / 更客气 / 更明确")
            appendLine("3. 保持原意，不要新增时间、金额、承诺等原文没有的信息")
            appendLine("4. 不要解释、不要编号、不要引号")
            append("只输出 JSON 字符串数组，例如 [\"好的\",\"我看看\",\"稍等我确认下\"]")
        }
        val raw = AiClient.chat(
            provider,
            "你是中文表达助手。只输出 JSON 数组。",
            prompt,
            maxTokens = 400,
            temperature = 0.8
        )
        parse(raw, count)
    }

    /**
     * 裁剪屏幕上下文：只保留最近一段，防止长聊天把 prompt 撑爆。
     * 规则：
     * 1. 行数超过 [MAX_CONTEXT_LINES] 只留最近那些行（聊天重点是最后几条）；
     * 2. 单行超过 [MAX_LINE_CHARS] 截断并保留开头；
     * 3. 总字符超过 [MAX_CONTEXT_CHARS] 时从最旧开始丢，至少保留最近 3 行。
     *
     * @return 裁剪后的行 + 是否发生过裁剪（供提示语使用）
     */
    internal fun trimContext(lines: List<String>): Pair<List<String>, Boolean> {
        if (lines.isEmpty()) return emptyList<String>() to false
        var trimmed = false
        var keep = lines
        if (keep.size > MAX_CONTEXT_LINES) {
            keep = keep.takeLast(MAX_CONTEXT_LINES)
            trimmed = true
        }
        keep = keep.map { line ->
            if (line.length > MAX_LINE_CHARS) {
                trimmed = true
                line.take(MAX_LINE_CHARS) + " …（内容过长已省略）"
            } else line
        }
        var total = keep.sumOf { it.length }
        while (total > MAX_CONTEXT_CHARS && keep.size > 3) {
            keep = keep.drop(1)
            total = keep.sumOf { it.length }
            trimmed = true
        }
        return keep to trimmed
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
