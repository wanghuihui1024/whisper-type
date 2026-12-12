package com.aiime.keyboard.ai

import android.graphics.Bitmap
import android.util.Base64
import com.aiime.keyboard.data.Provider
import com.aiime.keyboard.data.UsageStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 用智谱的免费视觉模型做手写识别。
 *
 * 百度手写 OCR 要单独注册 AK/SK；用户已经有智谱 Key 时，直接复用同一个通道，
 * 把画布 PNG 以 data URL 发给 /chat/completions 即可。实测 glm-4v-flash
 * 能读印刷体和手写体，且流式/非流式之外的文本接口都能走现有网络栈。
 */
object ZhipuVisionOcr {

    /** 免费视觉模型；glm-4.6v-flash 经常 1305（访问量过大），这个稳定。 */
    private const val MODEL = "glm-4v-flash"

    private const val TIMEOUT_CONNECT = 12_000
    private const val TIMEOUT_READ = 30_000

    private const val PROMPT =
        "图片是一次手写输入。请原样识别图中的手写文字。" +
            "只输出识别到的文字本身，不要解释、不要加引号、不要复述指令。"

    suspend fun recognize(provider: Provider, bitmap: Bitmap): String = withContext(Dispatchers.IO) {
        if (provider.baseUrl.isBlank() || provider.apiKey.isBlank()) {
            throw AiException("没有可用的智谱 AI 通道")
        }

        val png = ByteArrayOutputStream().apply {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        val imageUrl = "data:image/png;base64," + Base64.encodeToString(png, Base64.NO_WRAP)
        val body = JSONObject().apply {
            put("model", MODEL)
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray()
                .put(JSONObject().put("type", "text").put("text", PROMPT))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", imageUrl)))
            )))
            put("max_tokens", 300)
            put("temperature", 0.0)
        }.toString()

        val url = provider.baseUrl.trimEnd('/') + "/chat/completions"
        val conn = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw AiException("接口地址无效：$url")
        }
        val raw = try {
            conn.requestMethod = "POST"
            conn.connectTimeout = TIMEOUT_CONNECT
            conn.readTimeout = TIMEOUT_READ
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer " + provider.apiKey)
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = BufferedReader(
                (if (code in 200..299) conn.inputStream else conn.errorStream).reader(Charsets.UTF_8)
            ).use { it.readText() }
            if (code !in 200..299) throw AiException(friendly(code, text))
            text
        } catch (e: AiException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw AiException("识别超时，请重试")
        } catch (e: UnknownHostException) {
            throw AiException("网络不可用")
        } catch (e: SSLException) {
            throw AiException("安全连接失败")
        } finally {
            runCatching { conn.disconnect() }
        }

        val content = runCatching { JSONObject(raw) }
            .getOrElse { throw AiException("返回内容不是 JSON") }
            .optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content")
            .orEmpty()
        UsageStats.record(provider.id)
        clean(content)
    }

    /** 视觉模型爱补 ``` 代码块和「识别结果：」，手写输入只要纯文字。 */
    private fun clean(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("```")) {
            s = s.removePrefix("```").substringAfter('\n').substringBeforeLast("```").trim()
        }
        s = s.removePrefix("识别结果：").removePrefix("识别结果:").trim()
        return s.replace("\r", "").replace("\n", "")
    }

    private fun friendly(code: Int, body: String): String {
        val detail = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        }.getOrDefault("")
        val suffix = if (detail.isBlank()) "" else "：$detail"
        return when {
            code == 429 && detail.contains("访问量") -> "视觉模型繁忙，请稍后重试"
            code == 429 -> "请求太频繁，请稍后重试"
            code == 401 || code == 403 -> "API Key 无效或无权限$suffix"
            detail.contains("资源包") || detail.contains("余额") -> "视觉识别额度不足$suffix"
            else -> "识别失败（HTTP $code）$suffix"
        }
    }
}
