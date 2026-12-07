package com.aiime.keyboard.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.aiime.keyboard.BuildConfig
import com.aiime.keyboard.Diag
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 版本自动更新。
 *
 * 清单是服务端一个静态 JSON，发版时改这个文件即可让所有在线用户看到提示：
 * {
 *   "versionCode": 2,
 *   "versionName": "1.1.0",
 *   "apkUrl": "https://your.host/aiime/AiIme-1.1.0.apk",
 *   "size": 28123456,
 *   "sha256": "...",            // 可选，填了就校验
 *   "force": false,             // true = 不提示「稍后」
 *   "changelog": "1. 新增…\n2. 修复…"
 * }
 *
 * 也兼容 Gitee / GitHub 的 releases/latest 返回（tag_name + assets[].browser_download_url），
 * 那时没有 versionCode，就用 tag 号做语义化比较。
 */
object Updater {

    data class Info(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val changelog: String,
        val force: Boolean,
        val sizeBytes: Long,
        val sha256: String
    ) {
        val displayName: String get() = versionName.ifBlank { "新版本" }
    }

    private const val TIMEOUT_CONNECT = 10_000
    private const val TIMEOUT_READ = 20_000

    /** 已下载、等用户授权「安装未知应用」后续装的包 */
    @Volatile
    var pendingApk: File? = null

    fun manifestUrl(): String = BuildConfig.UPDATE_MANIFEST_URL.trim()

    /** 有新版本返回 Info，已是最新返回 null；网络/格式异常会抛出。 */
    fun checkForUpdate(): Info? {
        val url = manifestUrl()
        if (url.isEmpty()) return null
        val body = httpGet(url)
        val info = parse(body, url) ?: throw IOException("版本清单格式无法识别")
        Diag.d("update: remote=${info.versionName}(${info.versionCode}) local=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})")
        return if (isNewer(info)) info else null
    }

    fun isNewer(info: Info): Boolean {
        if (info.versionCode > 0) return info.versionCode > BuildConfig.VERSION_CODE
        return compareVersion(info.versionName, BuildConfig.VERSION_NAME) > 0
    }

    // region 解析

    private fun parse(body: String, baseUrl: String): Info? {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val json = root.optJSONObject("latest") ?: root.optJSONObject("update") ?: root

        // Gitee / GitHub releases/latest 形状
        if (json.optString("tag_name").isNotBlank()) return parseRelease(json, baseUrl)

        val name = normalize(
            json.optString("versionName")
                .ifBlank { json.optString("version_name") }
                .ifBlank { json.optString("version") }
        )
        val code = json.optInt("versionCode", json.optInt("version_code", json.optInt("code", 0)))
        val apk = json.optString("apkUrl")
            .ifBlank { json.optString("apk_url") }
            .ifBlank { json.optString("url") }
        if (apk.isBlank()) return null
        return Info(
            versionCode = code,
            versionName = name,
            apkUrl = absolute(apk, baseUrl),
            changelog = json.optString("changelog").ifBlank { json.optString("body") },
            force = json.optBoolean("force", false),
            sizeBytes = json.optLong("size", json.optLong("sizeBytes", 0L)),
            sha256 = json.optString("sha256")
        )
    }

    private fun parseRelease(json: JSONObject, baseUrl: String): Info? {
        val assets = json.optJSONArray("assets") ?: return null
        var apkUrl = ""
        var size = 0L
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val n = a.optString("name")
            if (!n.endsWith(".apk", ignoreCase = true)) continue
            apkUrl = a.optString("browser_download_url")
            size = a.optLong("size", 0L)
            if (apkUrl.isNotBlank()) break
        }
        if (apkUrl.isBlank()) return null
        return Info(
            versionCode = 0,
            versionName = normalize(json.optString("tag_name")),
            apkUrl = absolute(apkUrl, baseUrl),
            changelog = json.optString("body"),
            force = false,
            sizeBytes = size,
            sha256 = ""
        )
    }

    private fun normalize(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").trim()

    /** 相对路径按清单所在目录补全，方便把 apk 和 json 放同一目录。 */
    private fun absolute(link: String, baseUrl: String): String {
        if (link.startsWith("http://") || link.startsWith("https://")) return link
        val base = baseUrl.substringBeforeLast('/', "")
        return if (base.isEmpty()) link else "$base/${link.removePrefix("/")}"
    }

    /** 1.10.0 > 1.9.9，纯数字逐段比较，非数字段按 0 处理。 */
    fun compareVersion(a: String, b: String): Int {
        val pa = segments(a)
        val pb = segments(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrNull(i) ?: 0
            val y = pb.getOrNull(i) ?: 0
            if (x != y) return if (x > y) 1 else -1
        }
        return 0
    }

    private fun segments(v: String): List<Int> =
        normalize(v).split('.', '-', '_', '+')
            .map { s -> s.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }

    // endregion

    // region 下载与安装

    /** 下载到应用私有目录，边下边回报百分比（-1 表示服务器没给总长度）。 */
    fun download(
        context: Context,
        info: Info,
        onProgress: (percent: Int, downloaded: Long, total: Long) -> Unit
    ): File {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "update").apply { mkdirs() }
        // 清掉上一版的残留，避免占空间
        dir.listFiles()?.forEach { if (it.name != "aiime-${info.displayName}.apk") it.delete() }

        val target = File(dir, "aiime-${info.displayName}.apk")
        val tmp = File(dir, target.name + ".part")
        if (tmp.exists()) tmp.delete()

        val conn = open(info.apkUrl)
        try {
            if (conn.responseCode !in 200..299) throw IOException("下载失败（HTTP ${conn.responseCode}）")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.sizeBytes
            var downloaded = 0L
            var lastPercent = -2
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        val percent = if (total > 0) (downloaded * 100 / total).toInt() else -1
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress(percent, downloaded, total)
                        }
                    }
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            tmp.delete()
            throw if (e is IOException) e else IOException(e.message ?: "下载中断")
        } finally {
            conn.disconnect()
        }

        if (info.sha256.isNotBlank()) {
            val actual = sha256(target)
            if (!actual.equals(info.sha256, ignoreCase = true)) {
                target.delete()
                throw IOException("安装包校验失败，请重试")
            }
        }
        Diag.d("update: downloaded ${target.absolutePath} ${target.length()} bytes")
        return target
    }

    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    /** 跳「安装未知应用」授权页，用户返回后由 Activity.onResume 续装。 */
    fun openInstallPermission(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        if (runCatching { context.startActivity(intent) }.isFailure) {
            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)) }
        }
    }

    /** 拉起系统安装器；没权限时记下待装包并返回 false。 */
    fun installApk(context: Context, apk: File): Boolean {
        if (!apk.exists() || apk.length() <= 0) return false
        if (!canInstall(context)) {
            pendingApk = apk
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching { context.startActivity(intent) }.isSuccess
        if (ok) pendingApk = null
        return ok
    }

    // endregion

    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = TIMEOUT_CONNECT
        conn.readTimeout = TIMEOUT_READ
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "AiIme/${BuildConfig.VERSION_NAME} (Android)")
        return conn
    }

    private fun httpGet(url: String): String {
        Diag.d("update: GET $url")
        val conn = open(url)
        try {
            // 部分静态托管（Gitee raw、对象存储）会拦没有 Referer 的请求
            runCatching { URL(url) }.getOrNull()?.let {
                conn.setRequestProperty("Referer", "${it.protocol}://${it.host}/")
            }
            conn.setRequestProperty("Accept", "application/json, text/plain, */*")
            conn.setRequestProperty("Cache-Control", "no-cache")
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IOException("版本清单不可用（HTTP $code）")
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
