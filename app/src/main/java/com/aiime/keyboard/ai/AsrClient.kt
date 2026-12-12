package com.aiime.keyboard.ai

import com.aiime.keyboard.Diag
import com.aiime.keyboard.data.Provider
import com.aiime.keyboard.data.ProviderType
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 语音转文字客户端。
 *
 * 支持两类服务商，统一走 POST {base}/audio/transcriptions + multipart：
 *  - 智谱 glm-asr-2512：额外接受 stream=false 与 hotwords；返回 {"text":..}
 *  - OpenAI 兼容（硅基流动 FunAudioLLM/SenseVoiceSmall、XingChenAGI/XingChenASR-V3.2 等）：只需 file + model
 *
 * 格式差异按 provider.type 自动适配，模型名走 provider.asrModel（可在设置里改）。
 */
object AsrClient {

    private const val ENDPOINT = "/audio/transcriptions"

    private const val TIMEOUT_CONNECT = 12_000

    /** 1 秒音频通常 1~3 秒返回；25 秒足够，再长就是服务端卡了，不让键盘陪着等 */
    private const val TIMEOUT_READ = 25_000

    /**
     * 语音模型名。不再兜底成智谱的模型 —— 账号要是没配 ASR 模型（比如 DeepSeek），
     * 悄悄拿 glm-asr-2512 去请求只会换来一个看不懂的 404，不如直接说清楚。
     */
    private fun modelOf(provider: Provider): String =
        provider.asrModelName.ifBlank {
            throw AiException("没有配置语音识别模型，请到设置里选择支持语音转写的服务商")
        }

    /** 智谱专有字段（stream / hotwords）只发给智谱，避免第三方服务因未知字段报 400 */
    private fun isZhipu(provider: Provider): Boolean =
        provider.type == ProviderType.ZHIPU ||
            provider.baseUrl.contains("bigmodel.cn", ignoreCase = true)

    fun transcribe(
        provider: Provider,
        wav: ByteArray,
        hotwords: List<String> = emptyList(),
        /** ISO 语言码（zh/en/yue…）；空或 auto 表示不指定，交给模型自动判断 */
        language: String = ""
    ): String {
        if (provider.baseUrl.isBlank()) throw AiException("没有配置服务地址")
        if (provider.apiKey.isBlank() && !provider.type.keyOptional) {
            throw AiException("没有配置 API Key")
        }

        val model = modelOf(provider)
        val zhipu = isZhipu(provider)
        val boundary = "----aiime" + System.currentTimeMillis()
        val body = ByteArrayOutputStream(wav.size + 512).apply {
            write(("--" + boundary + "\r\n").toByteArray())
            write(("Content-Disposition: form-data; name=\"model\"\r\n\r\n").toByteArray())
            write(model.toByteArray())
            write("\r\n".toByteArray())

            if (zhipu) {
                write(("--" + boundary + "\r\n").toByteArray())
                write(("Content-Disposition: form-data; name=\"stream\"\r\n\r\n").toByteArray())
                write("false".toByteArray())
                write("\r\n".toByteArray())
            }

            if (zhipu && hotwords.isNotEmpty()) {
                val arr = org.json.JSONArray().apply { hotwords.take(100).forEach { put(it) } }
                write(("--" + boundary + "\r\n").toByteArray())
                write(("Content-Disposition: form-data; name=\"hotwords\"\r\n\r\n").toByteArray())
                write(arr.toString().toByteArray())
                write("\r\n".toByteArray())
            }

            // 语言/方言：OpenAI 兼容服务的标准字段，auto 时不发，避免不支持的实现报错
            if (language.isNotBlank() && !language.equals("auto", ignoreCase = true)) {
                write(("--" + boundary + "\r\n").toByteArray())
                write(("Content-Disposition: form-data; name=\"language\"\r\n\r\n").toByteArray())
                write(language.toByteArray())
                write("\r\n".toByteArray())
            }

            write(("--" + boundary + "\r\n").toByteArray())
            write(
                ("Content-Disposition: form-data; name=\"file\"; filename=\"voice.wav\"\r\n")
                    .toByteArray()
            )
            write("Content-Type: audio/wav\r\n\r\n".toByteArray())
            write(wav)
            write("\r\n".toByteArray())

            write(("--" + boundary + "--\r\n").toByteArray())
        }.toByteArray()

        val url = provider.baseUrl.trimEnd('/') + ENDPOINT
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = TIMEOUT_CONNECT
            readTimeout = TIMEOUT_READ
            doOutput = true
            setRequestProperty("Authorization", "Bearer " + provider.apiKey)
            setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary)
            setRequestProperty("Accept", "application/json")
        }

        val raw = try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
            if (code !in 200..299) {
                Diag.d("asr http " + code + ": " + text.take(300))
                // 智谱是 {"error":{"code":1113,"message":".."}}，硅基流动是顶层 {"code":..,"message":".."}
                val root = runCatching { JSONObject(text) }.getOrNull()
                val err = root?.optJSONObject("error")
                // code 有时是数字有时是字符串（智谱实测 "1113"），optInt 解析不了字符串会返回 0，
                // 必须自己转，否则余额不足会被当成限流，提示完全对不上
                val codeNum = err?.opt("code").asIntOrNull()
                    ?: root?.opt("code").asIntOrNull() ?: 0
                val msg = (err?.optString("message").orEmpty().ifBlank { root?.optString("message").orEmpty() })
                val vendor = provider.name.ifBlank { provider.type.label }
                val friendly = when {
                    // 智谱余额不足实测是 HTTP 429 + code=1113，必须在限流分支之前命中。
                    // 硅基流动是 402 + code=30001（未实名或余额为 0 时连免费模型也拦）
                    codeNum == 1113 || codeNum == 30001 || code == 402 ||
                        msg.contains("余额不足") || msg.contains("资源包") ||
                        msg.contains("insufficient", true) || msg.contains("balance", true) ->
                        "语音服务被拒绝：$vendor 账户需完成实名认证并保证余额可用（免费模型也要实名）"
                    code == 401 || code == 403 || codeNum == 1001 ||
                        msg.contains("认证", true) || msg.contains("api key", true) ||
                        msg.contains("unauthorized", true) || msg.contains("invalid token", true) ->
                        "语音服务 Key 无效或未实名认证，请检查 $vendor 的配置"
                    code == 429 -> "请求太频繁，请稍后重试"
                    code == 404 -> "该服务商不支持语音识别，请换一家（推荐硅基流动）"
                    code == 400 && msg.isBlank() -> "语音格式被拒绝，请检查语音模型名"
                    else -> msg.takeIf { it.isNotBlank() } ?: ("语音识别失败（HTTP " + code + "）")
                }
                throw AiException(friendly)
            }
            text
        } catch (e: SocketTimeoutException) {
            throw AiException("语音识别超时，请重试")
        } catch (e: UnknownHostException) {
            throw AiException("网络不可用")
        } catch (e: SSLException) {
            throw AiException("安全连接失败")
        } finally {
            runCatching { conn.disconnect() }
        }

        val json = runCatching { JSONObject(raw) }
            .getOrElse { throw AiException("返回内容不是 JSON") }
        val text = json.optString("text").trim()
        // 静音段返回空串是正常结果（服务端 200 + text:""），不是错误：
        // 用户说完话停顿那几秒都会产生这种包，当错误提示会一直弹「识别失败」。
        if (text.isBlank()) {
            Diag.d("asr empty: " + raw.take(200))
            return ""
        }
        return text
    }

    /** 服务端错误码可能是数字或字符串，统一转成 Int；实在转不出返回 null */
    private fun Any?.asIntOrNull(): Int? = when (this) {
        is Number -> toInt()
        is String -> trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
        else -> null
    }
}
