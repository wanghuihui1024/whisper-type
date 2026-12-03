package com.aiime.keyboard

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.aiime.keyboard.ai.ReplyEngine
import com.aiime.keyboard.data.Prefs
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 划词处理入口：注册 ACTION_PROCESS_TEXT 后，
 * 用户在任意应用的文字选择菜单里能直接看到「轻语 AI」。
 *
 * 比读屏抓选区可靠得多——不用无障碍权限，选区由系统传进来，
 * 处理完把结果回写给原应用（readOnly=false 时可直接替换原文）。
 */
class ProcessTextActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var sourceText: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sourceText = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
        if (sourceText.isBlank()) {
            finish()
            return
        }
        showActions()
    }

    private fun showActions() {
        val provider = Prefs.activeProvider()
        if (provider == null || !provider.ready) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.pt_title)
                .setMessage(R.string.pt_need_provider)
                .setPositiveButton(R.string.privacy_ok) { _, _ -> finish() }
                .setOnDismissListener { finish() }
                .show()
            return
        }

        val labels = arrayOf(
            getString(R.string.ai_polish),
            getString(R.string.ai_shorten),
            getString(R.string.ai_expand),
            getString(R.string.pt_translate_en),
            getString(R.string.pt_summarize)
        )
        val asks = arrayOf(
            getString(R.string.ai_ask_polish),
            getString(R.string.ai_ask_shorten),
            getString(R.string.ai_ask_expand),
            "翻译成英语",
            "用一句话概括要点"
        )

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pt_title)
            .setItems(labels) { _, which ->
                run(asks[which])
            }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun run(instruction: String) {
        val provider = Prefs.activeProvider()
        if (provider == null || !provider.ready) {
            finish()
            return
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { ReplyEngine.rewrite(provider, sourceText, instruction) }.getOrNull()
            }
            if (result.isNullOrBlank()) {
                finish()
                return@launch
            }
            val data = Intent().apply {
                putExtra(Intent.EXTRA_PROCESS_TEXT, result as CharSequence)
            }
            setResult(Activity.RESULT_OK, data)
            finish()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
