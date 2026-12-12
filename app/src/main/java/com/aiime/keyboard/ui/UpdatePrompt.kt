package com.aiime.keyboard.ui

import android.app.Activity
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 新版本提示：标题 + 更新说明 + 「立即更新 / 稍后再说」。
 * 强制更新（清单里 force=true）只留一个按钮，且不能点外部取消。
 */
object UpdatePrompt {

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
        Regex("^\\s*(?:[（(]?\\d{1,2}[)）.、:：]|[\u2460-\u2473]|[-*+·•])\\s*")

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

    /** 下载进度弹窗 → 完成后拉起系统安装器。 */
    private fun startDownload(activity: AppCompatActivity, info: Updater.Info) {
        if (busy) return
        busy = true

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
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (8 * density).toInt(), pad, 0)
            addView(status)
            addView(bar)
        }

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_downloading)
            .setView(container)
            .setCancelable(false)
            .show()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope.launch {
            fun alive() = !activity.isFinishing && !activity.isDestroyed

            try {
                val apk = withContext(Dispatchers.IO) {
                    Updater.download(activity.applicationContext, info) { percent, done, total ->
                        activity.runOnUiThread {
                            if (!alive()) return@runOnUiThread
                            if (percent < 0) {
                                status.text = activity.getString(
                                    R.string.update_download_unknown,
                                    readableSize(done)
                                )
                            } else {
                                bar.isIndeterminate = false
                                bar.setProgressCompat(percent, true)
                                status.text = activity.getString(
                                    R.string.update_download_progress,
                                    percent,
                                    readableSize(done),
                                    readableSize(total)
                                )
                            }
                        }
                    }
                }
                if (alive()) dialog.dismiss()
                if (!Updater.installApk(activity.applicationContext, apk)) {
                    // 缺「安装未知应用」权限：引导授权，返回后自动续装
                    if (alive()) {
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
            } catch (e: Exception) {
                if (alive()) {
                    dialog.dismiss()
                    MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.update_failed)
                        .setMessage(e.message ?: activity.getString(R.string.update_failed_body))
                        .setPositiveButton(R.string.dialog_ok, null)
                        .show()
                }
            } finally {
                busy = false
                scope.cancel()
            }
        }
    }

    /** 用户从授权页回来后继续安装：Activity.onResume 里调用。 */
    fun resumePendingInstall(activity: Activity) {
        val apk = Updater.pendingApk ?: return
        if (!Updater.canInstall(activity)) return
        Updater.installApk(activity, apk)
    }

    fun readableSize(bytes: Long): String = when {
        bytes <= 0 -> "—"
        bytes >= 1024L * 1024 * 1024 -> String.format("%.2f GB", bytes / 1024.0 / 1024 / 1024)
        bytes >= 1024L * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024)
        bytes >= 1024 -> String.format("%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
