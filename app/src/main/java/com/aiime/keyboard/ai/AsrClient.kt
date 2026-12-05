package com.aiime.keyboard.ai

import com.aiime.keyboard.Diag
import com.aiime.keyboard.data.Provider
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 语音转文字客户端（智谱 glm-asr-2512）。
 *
 * 接口：POST {base}/audio/transcriptions，multipart/form-data
 *   - model: glm-asr-2512
 *   - file: WAV 二进制（官方示例用 file；必须带 filename + Content-Type）
 *   - stream: false
 * 返回 {"id":..,"text":"识别的文字"}。
 *
 * 复用当前 provider 的 baseUrl / apiKey；智谱官方是
 * https://open.bigmodel.cn/api/paas/v4。
 */
object AsrClient {

    private const val ENDPOINT = "/audio/transcriptions"
    private const val MODEL = "glm-asr-2512"
    private const val TIMEOUT_CONNECT = 12_000
    private const val TIMEOUT_READ = 60_000

    fun transcribe(
        provider: Provider,
        wav: ByteArray,
        hotwords: List<String> = emptyList()
    ): String {
        if (provider.baseUrl.isBlank()) throw AiException("没有配置服务地址")
        if (provider.apiKey.isBlank()) throw AiException("没有配置 API Key")

        val boundary = "----aiime" + System.currentTimeMillis()
        val body = ByteArrayOutputStream(wav.size + 512).apply {
            write(("--" + boundary + "\r\n").toByteArray())
            write(("Content-Disposition: form-data; name=\"model\"\r\n\r\n").toByteArray())
            write(MODEL.toByteArray())
            write("\r\n".toByteArray())

            write(("--" + boundary + "\r\n").toByteArray())
            write(("Content-Disposition: form-data; name=\"stream\"\r\n\r\n").toByteArray())
            write("false".toByteArray())
            write("\r\n".toByteArray())

            if (hotwords.isNotEmpty()) {
                val arr = org.json.JSONArray().apply { hotwords.take(100).forEach { put(it) } }
                write(("--" + boundary + "\r\n").toByteArray())
                write(("Content-Disposition: form-data; name=\"hotwords\"\r\n\r\n").toByteArray())
                write(arr.toString().toByteArray())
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
                val err = runCatching { JSONObject(text).optJSONObject("error") }.getOrNull()
                val codeNum = err?.optInt("code") ?: 0
                val msg = err?.optString("message").orEmpty()
                // 余额不足（1113）要给出可操作的提示，而不是把服务端原文糊给用户
                val friendly = when {
                    codeNum == 1113 || msg.contains("余额不足") || msg.contains("资源包") ->
                        "语音服务余额不足，请到智谱开放平台充值后重试"
                    codeNum == 1001 || msg.contains("认证") || msg.contains("api key") ->
                        "语音服务 API Key 无效，请到设置里重新填写"
                    code == 429 -> "请求太频繁，请稍后重试"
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
        if (text.isBlank()) {
            Diag.d("asr empty: " + raw.take(200))
            throw AiException("没有识别出内容")
        }
        return text
    }
}
