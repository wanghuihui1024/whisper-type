package com.aiime.keyboard.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.aiime.keyboard.BuildConfig
import com.aiime.keyboard.Diag
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 版本自动更新，数据源是 Gitee / GitHub 的发行版（Release）。
 *
 * 发版流程（不需要额外维护 JSON）：
 *   1. 改 versionCode / versionName，打包
 *   2. 打 tag（v1.1.1）→ 建发行版 → 把 apk 作为附件上传 → 发布
 *   3. 用户打开应用 → 自动读到最新发行版 → 弹窗 → 下载附件 → 安装
 *
 * 版本比较：发行版接口拿不到 versionCode，用 tag 号做语义化比较（v1.1.1 > v1.1.0）；
 * 若想用整数比较，在发行版说明里写一行 `versionCode: 3` 即可优先采用。
 */
object Updater {

    /** 仅调试形态有效：伪造一条最新版本信息看更新弹窗排版，正式包永远返回 null。 */
    fun mockLatest(): Info? {
        if (!BuildConfig.DEBUG) return null
        return Info(
            versionCode = Int.MAX_VALUE,
            versionName = "9.9.9",
            apkUrl = "http://127.0.0.1/update.apk",
            changelog = "新增按键声音效；修复状态栏图标;\n优化启动速度：版本号已带序号不会重复编号",
            force = false,
            sizeBytes = 12L * 1024 * 1024,
            sha256 = ""
        )
    }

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

    /** 仓库还没有发行版 / 发行版没挂 apk：既不是错误，也不该弹窗。 */
    class NoReleaseException(message: String) : IOException(message)

    private const val TIMEOUT_CONNECT = 10_000
    private const val TIMEOUT_READ = 20_000

    /** 已下载、等用户授权「安装未知应用」后续装的包 */
    @Volatile
    var pendingApk: File? = null

    /**
     * 最近一次检查到的新版本。键盘里查过一次后存这里，
     * 主界面（同一个进程）拿到就直接弹窗，不必重复请求接口。
     */
    @Volatile
    var cachedLatest: Info? = null

    /** 支持多个源，用 ; 或 , 分隔，按顺序尝试。 */
    fun manifestUrls(): List<String> =
        BuildConfig.UPDATE_MANIFEST_URL
            .split(';', ',', ' ', '\n')
            .map { it.trim() }
            .filter { it.startsWith("http://") || it.startsWith("https://") }

    /** 兼容旧调用方：只关心「有没有配置源」时用这个。 */
    fun manifestUrl(): String = manifestUrls().firstOrNull() ?: ""

    /** 有新版本返回 Info，已是最新返回 null；全部源都失败才抛异常。 */
    fun checkForUpdate(): Info? {
        val urls = manifestUrls()
        if (urls.isEmpty()) return null
        var seenNoRelease: NoReleaseException? = null
        var lastError: Exception? = null

        for (url in urls) {
            try {
                val info = parse(httpGet(url), url)
                Diag.d(
                    "update: ${info.versionName}(${info.versionCode}) via ${hostOf(url)} " +
                        "local=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})"
                )
                return if (isNewer(info)) info else null
            } catch (e: NoReleaseException) {
                Diag.d("update: no release at ${hostOf(url)} (${e.message})")
                seenNoRelease = e
            } catch (e: Exception) {
                Diag.d("update: source failed ${hostOf(url)} ${e.message}")
                lastError = e
            }
        }
        // 所有源都只是「没发布」→ 当作已是最新，别打扰用户
        if (lastError == null) throw seenNoRelease ?: IOException("没有可用的版本源")
        throw lastError
    }

    fun isNewer(info: Info): Boolean {
        if (info.versionCode > 0) return info.versionCode > BuildConfig.VERSION_CODE
        return compareVersion(info.versionName, BuildConfig.VERSION_NAME) > 0
    }

    // region 解析

    private fun parse(body: String, baseUrl: String): Info {
        val trimmed = body.trimStart()
        if (trimmed.startsWith("[")) {
            // /releases 列表：优先稳定版，其次最新一条
            val arr = JSONArray(body)
            val candidates = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            val picked = candidates.firstOrNull { !it.optBoolean("prerelease") && !it.optBoolean("draft") }
                ?: candidates.firstOrNull()
                ?: throw NoReleaseException("发行版列表为空")
            return parseRelease(picked, baseUrl)
        }

        val root = runCatching { JSONObject(body) }.getOrElse { throw IOException("版本接口返回的不是 JSON") }
        val json = root.optJSONObject("latest") ?: root.optJSONObject("update") ?: root

        if (json.optString("tag_name").isNotBlank()) return parseRelease(json, baseUrl)

        // 自定义清单（保留兼容）：{ versionCode, versionName, apkUrl, changelog, force }
        val apk = json.optString("apkUrl")
            .ifBlank { json.optString("apk_url") }
            .ifBlank { json.optString("url") }
        if (apk.isBlank()) throw NoReleaseException("没有找到 apk 地址")
        return Info(
            versionCode = json.optInt("versionCode", json.optInt("version_code", json.optInt("code", 0))),
            versionName = normalize(
                json.optString("versionName")
                    .ifBlank { json.optString("version_name") }
                    .ifBlank { json.optString("version") }
                    .ifBlank { json.optString("tag_name") }
            ),
            apkUrl = absolute(apk, baseUrl),
            changelog = plainText(json.optString("changelog").ifBlank { json.optString("body") }),
            force = json.optBoolean("force", false),
            sizeBytes = json.optLong("size", json.optLong("sizeBytes", 0L)),
            sha256 = json.optString("sha256")
        )
    }

    /** Gitee / GitHub 发行版对象：tag_name + body + assets[]。 */
    private fun parseRelease(json: JSONObject, baseUrl: String): Info {
        val tag = normalize(json.optString("tag_name"))
        if (tag.isBlank()) throw NoReleaseException("发行版缺少 tag")

        val assets = json.optJSONArray("assets") ?: JSONArray()
        var apkUrl = ""
        var size = 0L
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            if (!a.optString("name").endsWith(".apk", ignoreCase = true)) continue
            apkUrl = a.optString("browser_download_url").ifBlank { a.optString("download_url") }
            size = a.optLong("size", 0L)
            if (apkUrl.isNotBlank()) break
        }
        if (apkUrl.isBlank()) throw NoReleaseException("发行版没有挂 apk 附件")

        val body = plainText(json.optString("body"))
        return Info(
            versionCode = versionCodeFrom(json.optString("body")),
            versionName = tag,
            apkUrl = absolute(apkUrl, baseUrl),
            changelog = body,
            force = json.optBoolean("force", false) || json.optString("body").contains("[强制更新]"),
            sizeBytes = size,
            sha256 = json.optString("sha256")
        )
    }

    /**
     * 发行版接口没有 versionCode。想用整数比较（更稳）就在发行版说明里写一行：
     *   versionCode: 3
     * 不写就走 tag 号比较。
     */
    private fun versionCodeFrom(body: String): Int =
        Regex("(?i)versioncode\\s*[:=]\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    private fun normalize(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").trim()

    /** 相对路径按清单所在目录补全。 */
    private fun absolute(link: String, baseUrl: String): String {
        if (link.startsWith("http://") || link.startsWith("https://")) return link
        val base = baseUrl.substringBeforeLast('/', "")
        return if (base.isEmpty()) link else "$base/${link.removePrefix("/")}"
    }

    /** 1.10.0 > 1.9.9，逐段数字比较，非数字段按 0 处理。 */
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

    /** 发行版说明是 Markdown，弹窗里只展示纯文本。 */
    private fun plainText(raw: String): String {
        if (raw.isBlank()) return ""
        var s = raw.replace("\r\n", "\n")
        s = s.replace(Regex("!\\[[^]]*]\\([^)]*\\)"), "")
        s = s.replace(Regex("\\[([^]]+)]\\([^)]*\\)"), "$1")
        s = s.replace(Regex("(?m)^\\s{0,3}#{1,6}\\s*"), "")
        s = s.replace(Regex("(?m)^\\s*[-*+]\\s+"), "· ")
        s = s.replace(Regex("(?m)^\\s*[-*_]{3,}\\s*$"), "")
        s = s.replace(Regex("`{1,3}"), "")
        s = s.replace(Regex("\\*\\*|__|~~"), "")
        s = s.replace(Regex("(?m)^>\\s?"), "")
        s = s.replace(Regex("[ \\t]+\\n"), "\n")
        s = s.replace(Regex("\n{3,}"), "\n\n")
        return s.trim()
    }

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
        // 终极校验：签名证书必须与已装应用一致。
        // 指望 sha256 挡不住捣乱——哈希就写在发行版说明里，能改说明的人也能换包；
        // 而签名没法伪造，别人重新打包的包名相同但证书不同，直接拒绝。
        if (!verifySigner(context, target)) {
            target.delete()
            throw IOException("安装包签名与当前版本不一致，已阻止安装")
        }
        Diag.d("update: downloaded ${target.absolutePath} ${target.length()} bytes")
        return target
    }

    /**
     * 下载到的 apk 是否由同一张证书签名。返回 false 说明包被替换过（或本机装的是别处来源的包）。
     * 不写死指纹：跟当前安装的包即时比对，换签名重新发版也不会误判。
     */
    fun verifySigner(context: Context, apk: File): Boolean {
        if (!apk.exists() || apk.length() <= 0) return false
        val pm = context.packageManager
        val self = runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                .signatures?.map { sha256Of(it.toByteArray()) }?.toSet()
        }.getOrNull()
        if (self.isNullOrEmpty()) return false
        val target = runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES)
                ?.signatures?.map { sha256Of(it.toByteArray()) }?.toSet()
        }.getOrNull()
        if (target.isNullOrEmpty()) return false
        val same = self == target
        if (!same) Diag.e("update: signer mismatch self=$self target=$target")
        return same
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
        // Gitee 附件下载会校验 Referer，缺了容易被 403
        runCatching { URL(url) }.getOrNull()?.let {
            conn.setRequestProperty("Referer", "${it.protocol}://${it.host}/")
        }
        return conn
    }

    private fun httpGet(url: String): String {
        Diag.d("update: GET ${hostOf(url)}")
        val conn = open(url)
        try {
            conn.setRequestProperty("Accept", "application/json, text/plain, */*")
            conn.setRequestProperty("Cache-Control", "no-cache")
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return when (code) {
                in 200..299 -> text
                403 -> throw IOException("仓库未公开或接口受限（403）")
                404 -> {
                    // Gitee 对私有/不存在的仓库也回 404，靠 body 区分：
                    // 仓库不可见 → 真错误；仓库可见但没发版 → 静默当作已是最新
                    if (text.contains("Not Found Project", ignoreCase = true)) {
                        throw IOException("仓库不存在或未公开（404）")
                    }
                    throw NoReleaseException("还没有发布版本（404）")
                }
                else -> throw IOException("版本接口不可用（HTTP $code）")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun hostOf(url: String): String =
        runCatching { URL(url).host }.getOrDefault(url.take(40))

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

    private fun sha256Of(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
