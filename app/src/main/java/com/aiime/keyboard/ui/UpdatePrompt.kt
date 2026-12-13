package com.aiime.keyboard.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aiime.keyboard.R
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.Updater
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.io.File

/**
 * 新版本提示：标题 + 更新说明 + 「立即更新 / 稍后再说」。
 * 强制更新（清单里 force=true）只留一个按钮，且不能点外部取消。
 *
 * 下载走系统下载器（DownloadManager）：弹窗可以随时关掉，下载在后台继续，
 * App 被杀掉也不影响；下完再通知用户来装。
 */
object UpdatePrompt {

    /** 进度弹窗已打开（防止重复入队下载）。 */
    private var busy = false

    /** 去掉发行版说明里的 versionCode / sha256 等技术字段，只给用户看人话。 */
    private val TECH_LINE = Regex(
        "^\\s*(versionCode|version_code|sha256|SHA256)\\s*[:：]",
        RegexOption.IGNORE_CASE
    )

    private fun sanitize(text: String): String = text.lineSequence()
        .filterNot { TECH_LINE.containsMatchIn(it) }
        .joinToString("\n")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

    /** 行首已有的序号/项目符号（1. / （2） / ① / - / · ）统一去掉，改用我们自己重排的编号。 */
    private val ITEM_PREFIX =
        Regex("^\\s*(?:[（(]?\\d{1,2}[)）.、:：]|[①-⑳]|[-*+·•])\\s*")

    /** 换行和分号都视为功能点分隔符：以前几个功能点写成一句用「；」连起来，现在一条一行。 */
    private val ITEM_SEPARATOR = Regex("[；;]+\\s*|\\n+")

    /**
     * 更新说明重排：一个功能点一行，前面加数字序号。
     * 输入里已经有序号也不会重复编号（先剥掉再重排），所以发版脚本编不编号都能正确显示。
     */
    private fun itemize(text: String): String {
        val items = ITEM_SEPARATOR.split(text)
            .map { it.replace(Regex("[ \\t\\u3000]+"), " ").trim() }
            .map { it.replace(ITEM_PREFIX, "").trim() }
            .map { it.trimEnd('。', '；', ';', '，', ',', ' ') }
            .filter { it.isNotEmpty() }
        if (items.isEmpty()) return ""
        if (items.size == 1) return items.first()
        return items.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n")
    }

    fun show(activity: AppCompatActivity, info: Updater.Info) {
        val changelog = itemize(sanitize(info.changelog))
        val body = buildString {
            if (changelog.isNotBlank()) append(changelog)
            if (info.sizeBytes > 0) {
                if (isNotEmpty()) append("\n\n")
                append(activity.getString(R.string.update_size, readableSize(info.sizeBytes)))
            }
        }.ifBlank { activity.getString(R.string.update_no_changelog) }

        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.update_title, info.displayName))
            .setMessage(body)
            .setPositiveButton(R.string.update_now) { _, _ -> startDownload(activity, info) }

        if (info.force) {
            builder.setCancelable(false)
        } else {
            builder.setNegativeButton(R.string.update_later) { _, _ ->
                Prefs.updateSkippedVersion = info.displayName
            }
        }
        builder.show()
    }

    /**
     * 开始下载：交给系统下载器，弹窗只负责看进度。
     *
     * 弹窗关掉不影响下载——用户在界面上的任何操作（下拉通知栏、回家、杀进程）
     * 都不会打断已经排进系统下载器的任务。
     */
    private fun startDownload(activity: AppCompatActivity, info: Updater.Info) {
        if (busy) return
        busy = true

        val id = Updater.startDownload(activity.applicationContext, info)

        val density = activity.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val status = TextView(activity).apply {
            text = activity.getString(R.string.update_download_starting)
            textSize = 13f
            setTextColor(ContextCompat.getColor(activity, R.color.on_surface))
        }
        val bar = LinearProgressIndicator(activity).apply {
            isIndeterminate = true
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * density).toInt() }
        }
        val hint = TextView(activity).apply {
            text = activity.getString(R.string.update_download_bg_hint)
            textSize = 12f
            setTextColor(ContextCompat.getColor(activity, R.color.on_surface))
            alpha = 0.7f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * density).toInt() }
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * density).toInt(), pad, 0)
            addView(status)
            addView(bar)
            addView(hint)
        }

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_downloading)
            .setView(container)
            .setNegativeButton(R.string.update_download_bg_btn) { _, _ -> }
            .show()

        // 关掉弹窗只是不看进度了，下载照跑
        val job = SupervisorJob()
        val scope = CoroutineScope(job + Dispatchers.Main.immediate)
        scope.launch {
            Updater.progress.collect { st ->
                if (st == null || st.id != id) return@collect
                if (st.done || st.failed) {
                    dialog.dismiss()
                    return@collect
                }
                if (!dialog.isShowing) return@collect
                if (st.total > 0) {
                    bar.isIndeterminate = false
                    bar.setProgressCompat(st.percent, true)
                    status.text = activity.getString(
                        R.string.update_download_progress,
                        st.percent,
                        readableSize(st.downloaded),
                        readableSize(st.total)
                    )
                } else {
                    bar.isIndeterminate = true
                    status.text = activity.getString(
                        R.string.update_download_unknown,
                        readableSize(st.downloaded)
                    )
                }
            }
        }
        dialog.setOnDismissListener {
            job.cancel()
            busy = false
        }

        // 后台下载完要靠通知把用户叫回来装，Android 13+ 需要通知权限
        activity.window.decorView.postDelayed({
            if (!activity.isFinishing && !activity.isDestroyed) ensureNotifyPermission(activity)
        }, 600)
    }

    /** Android 13+ 需要 POST_NOTIFICATIONS 才能发通知，缺了只影响提醒，不影响下载。 */
    private fun ensureNotifyPermission(activity: AppCompatActivity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            activity,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return
        runCatching { activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2001) }
    }

    /**
     * 下载完成：直接拉起系统安装器。
     * 缺「安装未知应用」权限时记下待装包，返回后由 onResume 续装。
     */
    fun installNow(activity: AppCompatActivity, apk: File) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!Updater.installApk(activity.applicationContext, apk)) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.update_install_permission_title)
                .setMessage(R.string.update_install_permission_body)
                .setNegativeButton(R.string.dialog_cancel, null)
                .setPositiveButton(R.string.update_install_permission_go) { _, _ ->
                    Updater.openInstallPermission(activity)
                }
                .show()
        }
    }

    /** 下载失败提示。 */
    fun showError(activity: AppCompatActivity, message: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_failed)
            .setMessage(message.ifBlank { activity.getString(R.string.update_failed_body) })
            .setPositiveButton(R.string.dialog_ok, null)
            .show()
    }

    /**
     * 回到 App 时处理待装的包。
     *
     * 两种来源：① 刚从「安装未知应用」授权页回来 —— 直接续装；
     * ② 上次下完了但没装（如今天下、明天才点）—— 问一下再装，不硬弹。
     */
    fun resumePendingInstall(activity: Activity) {
        Updater.restorePending(activity)
        val apk = Updater.pendingApk ?: return
        if (!Updater.canInstall(activity)) return

        if (Updater.awaitingPermission) {
            Updater.awaitingPermission = false
            Updater.installApk(activity, apk)
            return
        }

        val version = Prefs.updateDownloadVersion
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.update_pending_title, version))
            .setMessage(R.string.update_pending_body)
            .setNegativeButton(R.string.update_later) { _, _ -> }
            .setPositiveButton(R.string.update_pending_install) { _, _ ->
                Updater.installApk(activity, apk)
            }
            .show()
    }

    fun readableSize(bytes: Long): String = when {
        bytes <= 0 -> "—"
        bytes >= 1024L * 1024 * 1024 -> String.format("%.2f GB", bytes / 1024.0 / 1024 / 1024)
        bytes >= 1024L * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024)
        bytes >= 1024 -> String.format("%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
