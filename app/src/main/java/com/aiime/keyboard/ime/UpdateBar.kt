package com.aiime.keyboard.ime

import android.content.Intent
import android.view.View
import com.aiime.keyboard.Diag
import com.aiime.keyboard.EXTRA_OPEN_UPDATE
import com.aiime.keyboard.MainActivity
import com.aiime.keyboard.R
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.Updater
import com.aiime.keyboard.databinding.ViewKeyboardBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 键盘顶部的「有新版本」提示条。
 *
 * 检查做 12 小时节流（[Updater.AUTO_CHECK_INTERVAL_MS]），避免每次弹键盘都打版本源——
 * Gitee 有 60 次/小时/IP 的限流，键盘一天弹几十次很容易撞上。
 * 点「去更新」不在输入法里弹安装器（服务弹不了系统对话框），跳主界面走完整流程。
 */
class UpdateBar(
    private val binding: () -> ViewKeyboardBinding?,
    private val scope: CoroutineScope,
    private val string: (Int, Array<out Any>) -> String,
    private val accent: () -> Int,
    private val startActivity: (Intent) -> Unit,
    private val hideSelf: () -> Unit
) {

    private var checking = false

    /** 有新版本就出一行；静默检查失败就什么也不做 */
    fun maybeCheck() {
        Updater.cachedLatest?.let {
            render(it)
            return
        }
        if (checking) return
        if (Updater.manifestUrl().isEmpty()) return
        if (System.currentTimeMillis() - Prefs.updateLastCheck < Updater.AUTO_CHECK_INTERVAL_MS) return
        Prefs.updateLastCheck = System.currentTimeMillis()
        checking = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { Updater.checkForUpdate() }
                    .onFailure { Diag.d("update(svc) failed: ${it.message}") }
            }
            checking = false
            val info = result.getOrNull() ?: return@launch
            Updater.cachedLatest = info
            render(info)
        }
    }

    fun render(info: Updater.Info) {
        val b = binding() ?: return
        // 点过「暂不更新」的版本不在键盘里反复提
        if (info.displayName == Prefs.updateSkippedVersion) {
            if (b.updateBar.visibility != View.GONE) b.updateBar.visibility = View.GONE
            return
        }
        b.updateText.text = string(R.string.kb_update_text, arrayOf(info.displayName))
        b.updateText.setTextColor(accent())
        b.btnUpdateGo.setTextColor(accent())
        if (b.updateBar.visibility != View.VISIBLE) b.updateBar.visibility = View.VISIBLE
    }

    /** 输入法服务弹不了系统安装器，跳主界面走「弹窗 → 下载 → 安装」整条流程 */
    fun openPage(context: android.content.Context) {
        startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_OPEN_UPDATE, true)
        )
        hideSelf()
    }
}
