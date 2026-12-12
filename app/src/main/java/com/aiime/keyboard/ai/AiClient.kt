package com.aiime.keyboard.ai

import com.aiime.keyboard.data.AccountInfo
import com.aiime.keyboard.Diag
import com.aiime.keyboard.data.Provider
import com.aiime.keyboard.data.UsageStats
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class AiException(message: String) : Exception(message)

/**
 * 极薄的 OpenAI 兼容 HTTP 客户端，不引第三方网络库。
 * 三家都是 /chat/completions，账号信息则按各家能力走。
 */
object AiClient {

    private const val TIMEOUT_CONNECT = 12_000
    private const val TIMEOUT_READ = 60_000

    fun chat(
        provider: Provider,
        system: String,
        user: String,
        maxTokens: Int = 600,
        temperature: Double = 0.75
    ): String {
        val body = JSONObject().apply {
            put("model", provider.model)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", user))
            })
            put("temperature", temperature)
            put("max_tokens", maxTokens)
            put("stream", false)
            if (isThinkingModel(provider.model)) noThinkingJson(provider).let { extra ->
                extra.keys().forEach { k -> put(k, extra.get(k)) }
            }
        }
        val raw = post(provider.baseUrl.trimEnd('/') + "/chat/completions", provider.apiKey, body.toString())
        Diag.d(
            "chat: model=${provider.model} thinking=${if (isThinkingModel(provider.model)) "off" else "n/a"}" +
                " bodyLen=${body.toString().length}"
        )
        val json = runCatching { JSONObject(raw) }.getOrElse { throw AiException("返回内容不是 JSON") }
        val choices = json.optJSONArray("choices")
            ?: throw AiException(json.optJSONObject("error")?.optString("message") ?: "返回格式异常")
        if (choices.length() == 0) throw AiException("模型没有返回内容")
        val content = choices.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content")
            .orEmpty()
        if (content.isBlank()) throw AiException("模型返回为空")
        UsageStats.record(provider.id)
        return content
    }

    /**
     * 是否是会先输出「思考过程」的推理模型。
     * Qwen3 / GLM-4.5+ / DeepSeek-R1 这类：默认会先吐几百字内心戏再给答案，
     * 实测 Qwen3-8B 从 1.2 秒拖到 22 秒。输入法要的是秒回，必须关掉。
     *
     * UI 也要用它判断「这个模型到底有没有思考过程可看」，所以是 public。
     */
    fun isThinkingModel(model: String): Boolean {
        val m = model.lowercase()
        return m.contains("qwen3") || m.contains("glm-4.5") || m.contains("glm-4.6") ||
            m.contains("deepseek-r1") || m.contains("reasoner") || m.contains("thinking")
    }

    /** 不同服务商的关思考参数不一样，按 baseUrl 判断 */
    private fun noThinkingJson(provider: Provider): JSONObject {
        val host = provider.baseUrl.lowercase()
        return when {
            // 智谱：GLM-4.5 起用 thinking.type
            host.contains("bigmodel") -> JSONObject().put(
                "thinking", JSONObject().put("type", "disabled")
            )
            // 硅基流动等 OpenAI 兼容实现：enable_thinking
            else -> JSONObject().put("enable_thinking", false)
        }
    }

    /**
     * 开启思考的参数。只有确认支持的服务商才显式传：
     * 网关五花八门，给不认识的端点塞未知字段可能直接 400，那种情况宁可交给服务端默认。
     */
    private fun onThinkingJson(provider: Provider): JSONObject? {
        val host = provider.baseUrl.lowercase()
        return when {
            host.contains("bigmodel") -> JSONObject().put(
                "thinking", JSONObject().put("type", "enabled")
            )
            host.contains("siliconflow") || host.contains("dashscope") ->
                JSONObject().put("enable_thinking", true)
            // DeepSeek 官方 reasoner、vLLM / Ollama 等默认就吐 reasoning_content，不用传
            else -> null
        }
    }

    /** 非推理模型走「先想后答」时的格式要求，只加一次请求，不额外发第二次 */
    private const val INLINE_THINK_RULE =
        "输出格式要求：先在「思考：」后面用一到两句话写出你的解题思路（不超过 60 字，不要复述问题），" +
            "然后另起一行，用「答案：」引出给用户的最终回答。"

    /**
     * 从「先想后答」的输出里拆出（思考, 正文）。
     * 流式帧可能把分隔符拆开，所以只在累积后的完整文本上判断。
     */
    private fun splitInlineThink(raw: String): Pair<String, String> {
        for (sep in arrayOf("答案：", "答案:")) {
            val i = raw.indexOf(sep)
            if (i >= 0) {
                var head = raw.substring(0, i).trim()
                for (p in arrayOf("思考：", "思考:", "思路：", "思路:", "思考过程：")) {
                    head = head.removePrefix(p).trim()
                }
                return head to raw.substring(i + sep.length).trimStart()
            }
        }
        // 兜底：模型没按格式给「答案：」，那整段就是正文，顺手去掉残留的前缀
        var body = raw
        for (p in arrayOf("思考：", "思考:", "思路：", "思路:", "思考过程：")) {
            if (body.startsWith(p)) body = body.removePrefix(p).trimStart()
        }
        return "" to body
    }

    /**
     * 流式对话：边收边回调，让用户看到「正在写」而不是干等。
     *
     * 思考过程有两条路，对外都是同一个 (思考, 正文) 回调：
     * - 推理模型（qwen3 / glm-4.5 / r1…）：thinking=true 时保留服务端推来的 reasoning_content；
     * - 普通模型（glm-4-flash、deepseek-chat 这类根本没有内心戏）：thinking=true 时改用
     *   「先想后答」提示词，一次请求里让模型先写思路再写答案，本地按「答案：」切开。
     *   所以任何模型点开开关都能看到思考区，而不是一片空白。
     *
     * @param thinking true 时展示思考过程；false 时推理模型关闭思考，直接出正文
     * @param turns    多轮对话历史（见 [AiMemory]），按时间顺序，最后一条应是本轮提问
     * @param onDelta  (思考全文, 正文全文)，在 IO 线程回调，调用方自行切主线程
     * @return 最终正文
     */
    fun streamChat(
        provider: Provider,
        system: String,
        turns: List<AiTurn>,
        maxTokens: Int = 500,
        temperature: Double = 0.6,
        thinking: Boolean = false,
        imageModel: String = "",
        onDelta: (thinkingSoFar: String, contentSoFar: String) -> Unit
    ): String {
        // 带图片时改用视觉模型：同一个 Key/Base URL，只是模型 ID 不同
        val model = imageModel.ifBlank { provider.model }
        val nativeThink = isThinkingModel(model)
        val inlineThink = thinking && !nativeThink
        val sys = if (inlineThink) "$system\n\n$INLINE_THINK_RULE" else system
        val limit = if (inlineThink) maxTokens + 200 else maxTokens
        val body = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", sys))
                turns.forEach { t -> put(t.toMessageJson()) }
            })
            put("temperature", temperature)
            put("max_tokens", limit)
            put("stream", true)
            if (nativeThink) {
                val extra = if (thinking) onThinkingJson(provider) else noThinkingJson(provider)
                extra?.let { e -> e.keys().forEach { k -> put(k, e.get(k)) } }
            }
        }
        val url = provider.baseUrl.trimEnd('/') + "/chat/completions"
        Diag.d(
            "chat stream: model=$model thinking=$thinking native=$nativeThink " +
                "inline=$inlineThink turns=${turns.size} images=${turns.sumOf { it.images.size }}"
        )
        val conn = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw AiException("接口地址无效：$url")
        }
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = TIMEOUT_CONNECT
            conn.readTimeout = TIMEOUT_READ
            if (provider.apiKey.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer " + provider.apiKey)
            }
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "text/event-stream")
            conn.setRequestProperty("User-Agent", "AiIme/1.0 (Android)")
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val err = readAll(conn.errorStream)
                throw AiException(friendly(code, err))
            }

            val think = StringBuilder()
            val content = StringBuilder()
            BufferedReader(conn.inputStream.reader(Charsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val payload = line.removePrefix("data:").trim()
                    if (payload == "[DONE]") break
                    val json = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                    val delta = json.optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("delta") ?: continue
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
                    if (changed) {
                        if (inlineThink) {
                            val (t, b) = splitInlineThink(content.toString())
                            onDelta(t, b)
                        } else {
                            onDelta(think.toString(), content.toString())
                        }
                    }
                }
            }
            val answer = if (inlineThink) {
                splitInlineThink(content.toString()).second
            } else {
                content.toString()
            }.trim()
            if (answer.isBlank()) throw AiException("模型返回为空")
            UsageStats.record(provider.id)
            return answer
        } catch (e: AiException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw AiException("请求超时，请检查网络或接口地址")
        } catch (e: Exception) {
            throw AiException(e.message ?: "网络请求失败")
        } finally {
            conn.disconnect()
        }
    }

    /** 单轮流式对话（无历史）：一次性、无上下文的场景用这个。 */
    fun streamChat(
        provider: Provider,
        system: String,
        user: String,
        maxTokens: Int = 500,
        temperature: Double = 0.6,
        thinking: Boolean = false,
        imageModel: String = "",
        onDelta: (thinkingSoFar: String, contentSoFar: String) -> Unit
    ): String = streamChat(
        provider, system, listOf(AiTurn("user", user)),
        maxTokens, temperature, thinking, imageModel, onDelta
    )

    /**
     * 图片提问用哪个模型。优先用户设置；否则按服务商推断一个免费/常见的视觉模型。
     * 模型名本身已是视觉模型（qwen-vl / gpt-4o / gemini …）时直接用，不额外换。
     */
    fun visionModel(provider: Provider, configured: String = ""): String {
        if (configured.isNotBlank()) return configured.trim()
        val model = provider.model.lowercase()
        if (listOf("vl", "vision", "4v", "4o", "gemini", "step-1v").any { model.contains(it) }) {
            return provider.model
        }
        val host = provider.baseUrl.lowercase()
        return when {
            host.contains("bigmodel") -> "glm-4v-flash"
            host.contains("dashscope") -> "qwen-vl-max-latest"
            host.contains("api.openai.com") -> "gpt-4o-mini"
            host.contains("generativelanguage") -> "gemini-2.0-flash"
            else -> provider.model
        }
    }

    /**
     * OpenAI 兼容协议的多模态 content：文本 + 若干 image_url。
     * 纯文字轮次仍发字符串，保证不破坏现有的纯文本服务商。
     */
    private fun AiTurn.toMessageJson(): JSONObject = JSONObject()
        .put("role", role)
        .put("content", if (images.isEmpty()) {
            content
        } else {
            JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", content))
                images.forEach { url ->
                    put(JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", url)))
                }
            }
        })

    fun testConnection(provider: Provider): String {
        val reply = chat(provider, "只回复 pong", "ping", maxTokens = 12, temperature = 0.0)
        return reply.trim().take(40).ifBlank { "pong" }
    }

    /**
     * 账号信息：能查余额的走远端（DeepSeek），其余返回本地调用统计。
     * 自定义中转站若在 /user/balance 或 /me 返回 username / balance 字段也会被识别。
     */
    fun fetchAccount(provider: Provider): AccountInfo {
        if (provider.apiKey.isBlank() && !provider.type.keyOptional) {
            return AccountInfo(provider.id, note = "未填写 API Key")
        }
        val paths = when {
            provider.type.balancePath != null -> listOf(provider.type.balancePath)
            provider.type == com.aiime.keyboard.data.ProviderType.CUSTOM -> listOf("/me")
            else -> emptyList()
        }
        var lastError: String? = null
        for (path in paths) {
            val url = provider.baseUrl.trimEnd('/') + path
            val result = runCatching { get(url, provider.apiKey) }
            result.onSuccess { body ->
                parseAccount(provider, body)?.let { return it }
            }.onFailure { e ->
                lastError = e.message
            }
        }
        return AccountInfo(
            provider.id,
            balanceText = null,
            remote = false,
            note = if (paths.isEmpty()) "该服务未开放余额接口，显示本地调用统计" else lastError
        )
    }

    private fun parseAccount(provider: Provider, body: String): AccountInfo? {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val user = listOf("username", "name", "email", "nickname", "display_name", "displayName")
            .firstNotNullOfOrNull { key -> json.optString(key).takeIf { it.isNotBlank() } }

        val balance = parseBalance(json)
        if (user == null && balance == null) return null
        val available = if (json.has("is_available")) json.optBoolean("is_available", true) else true
        return AccountInfo(
            providerId = provider.id,
            userName = user,
            balanceText = balance,
            remote = true,
            note = if (available) null else "余额不足"
        )
    }

    private fun parseBalance(json: JSONObject): String? {
        // DeepSeek: { is_available, balance_infos: [{ currency, total_balance }] }
        json.optJSONArray("balance_infos")?.let { arr ->
            if (arr.length() > 0) {
                val info = arr.optJSONObject(0) ?: return null
                val currency = info.optString("currency", "CNY")
                val value = info.optString("total_balance").ifBlank {
                    info.optString("topped_up_balance")
                }
                if (value.isNotBlank()) return formatMoney(currency, value)
            }
        }
        for (key in listOf("balance", "total_balance", "credits", "points", "quota", "remain", "remain_point")) {
            if (json.has(key) && !json.isNull(key)) {
                val value = json.opt(key).toString()
                return if (json.opt(key) is Number) value else value
            }
        }
        return null
    }

    private fun formatMoney(currency: String, value: String): String {
        val symbol = when (currency.uppercase()) {
            "CNY", "RMB" -> "¥"
            "USD" -> "$"
            else -> "$currency "
        }
        val number = value.toDoubleOrNull()
        return if (number != null) symbol + String.format("%.2f", number) else symbol + value
    }

    private fun post(url: String, apiKey: String, body: String): String =
        request(url, apiKey, "POST", body)

    private fun get(url: String, apiKey: String): String =
        request(url, apiKey, "GET", null)

    private fun request(url: String, apiKey: String, method: String, body: String?): String {
        Diag.d("$method $url")
        val conn: HttpURLConnection
        try {
            conn = URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw AiException("接口地址无效：$url")
        }
        try {
            conn.requestMethod = method
            conn.connectTimeout = TIMEOUT_CONNECT
            conn.readTimeout = TIMEOUT_READ
            if (apiKey.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $apiKey")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "AiIme/1.0 (Android)")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val text = readAll(if (code in 200..299) conn.inputStream else conn.errorStream)
            if (code !in 200..299) {
                Diag.d("HTTP $code ${text.take(300)}")
                throw AiException(friendly(code, text))
            }
            Diag.d("HTTP $code ${text.length} chars")
            return text
        } catch (e: AiException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw AiException("请求超时，请检查网络或接口地址")
        } catch (e: UnknownHostException) {
            throw AiException("域名解析失败，请检查网络")
        } catch (e: SSLException) {
            throw AiException("HTTPS 连接失败：${e.message ?: "证书错误"}")
        } catch (e: Exception) {
            throw AiException(e.message ?: "网络请求失败")
        } finally {
            conn.disconnect()
        }
    }

    private fun readAll(stream: java.io.InputStream?): String {
        if (stream == null) return ""
        return BufferedReader(stream.reader(Charsets.UTF_8)).use { it.readText() }
    }

    private fun friendly(code: Int, body: String): String {
        val detail = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        }.getOrDefault("")
        val suffix = if (detail.isBlank()) "" else "：$detail"
        return when (code) {
            400 -> "请求参数有误$suffix"
            401, 403 -> "API Key 无效或无权限$suffix"
            402 -> "账户余额不足$suffix"
            404 -> "接口不存在，请检查 Base URL 是否需要带 /v1$suffix"
            429 -> "请求过于频繁，请稍后重试$suffix"
            in 500..599 -> "服务端异常（$code）$suffix"
            else -> "请求失败（$code）$suffix"
        }
    }
}
