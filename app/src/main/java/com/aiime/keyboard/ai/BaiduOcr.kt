package com.aiime.keyboard.ai

import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 百度「手写文字识别」。
 * 文档：https://ai.baidu.com/ai-doc/OCR/hk3h7y2qq
 * AK/SK 换取 access_token（有效期 30 天，这里内存缓存）。
 */
object BaiduOcr {

    private const val TOKEN_URL = "https://aip.baidubce.com/oauth/2.0/token"
    private const val HANDWRITING_URL = "https://aip.baidubce.com/rest/2.0/ocr/v1/handwriting"

    @Volatile
    private var token: String? = null

    @Volatile
    private var tokenTime: Long = 0L

    private const val TOKEN_TTL_MS = 25L * 24 * 60 * 60 * 1000

    suspend fun recognize(ak: String, sk: String, bitmap: Bitmap): String = withContext(Dispatchers.IO) {
        require(ak.isNotBlank() && sk.isNotBlank()) { "未配置手写识别的 API Key" }
        val access = ensureToken(ak, sk)

        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        val body = "image=" + URLEncoder.encode(b64, "UTF-8") +
            "&detect_direction=true"

        val json = post("$HANDWRITING_URL?access_token=$access", body)
        if (json.has("error_code")) {
            // token 失效时清缓存，让下次重新取
            if (json.optInt("error_code") in listOf(110, 111)) token = null
            throw IllegalStateException("识别失败：${json.optString("error_msg")} (${json.optInt("error_code")})")
        }
        val results = json.optJSONArray("results") ?: return@withContext ""
        val sb = StringBuilder()
        for (i in 0 until results.length()) {
            sb.append(results.optJSONObject(i)?.optString("words").orEmpty())
        }
        sb.toString()
    }

    private fun ensureToken(ak: String, sk: String): String {
        val cached = token
        if (cached != null && System.currentTimeMillis() - tokenTime < TOKEN_TTL_MS) return cached

        val url = "$TOKEN_URL?grant_type=client_credentials&client_id=$ak&client_secret=$sk"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        val text = try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        val json = JSONObject(text)
        if (json.has("error")) {
            throw IllegalStateException("获取 token 失败：${json.optString("error_description")}")
        }
        val value = json.optString("access_token")
        if (value.isBlank()) throw IllegalStateException("获取 token 失败")
        token = value
        tokenTime = System.currentTimeMillis()
        return value
    }

    private fun post(url: String, body: String): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 20000
        conn.readTimeout = 30000
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        return try {
            conn.outputStream.use { it.write(body.toByteArray()) }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            JSONObject(stream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }
}
