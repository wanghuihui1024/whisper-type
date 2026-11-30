package com.aiime.keyboard

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aiime.keyboard.ai.AccountCache
import com.aiime.keyboard.ai.AiClient
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.Provider
import com.aiime.keyboard.data.ProviderType
import com.aiime.keyboard.databinding.ActivityProviderEditBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ProviderEditActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ID = "provider_id"
    }

    private lateinit var binding: ActivityProviderEditBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var existing: Provider? = null
    private var type: ProviderType = ProviderType.DEEPSEEK
    private var testing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProviderEditBinding.inflate(layoutInflater)
        setContentView(binding.root)

        existing = intent.getStringExtra(EXTRA_ID)?.let { id ->
            Prefs.providers().firstOrNull { it.id == id }
        }

        existing?.let { p ->
            type = p.type
            binding.title.setText(R.string.edit_title_edit)
            binding.btnDelete.visibility = View.VISIBLE
            binding.etName.setText(p.name)
            binding.etBase.setText(p.baseUrl)
            binding.etModel.setText(p.model)
            binding.etKey.setText(p.apiKey)
            binding.swEnabled.isChecked = p.enabled
        } ?: run {
            binding.title.setText(R.string.edit_title_new)
            binding.etBase.setText(type.defaultBase)
            binding.etModel.setText(type.defaultModel)
        }
        binding.tvHint.text = type.hint

        renderTypes()

        binding.btnBack.setOnClickListener { finish() }
        binding.btnSave.setOnClickListener { save() }
        binding.btnTest.setOnClickListener { test() }
        binding.btnDelete.setOnClickListener { confirmDelete() }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun renderTypes() {
        val grid = binding.typeGrid
        grid.removeAllViews()
        ProviderType.entries.chunked(2).forEach { rowTypes ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }
            rowTypes.forEach { t ->
                val active = t == type
                val chip = TextView(this).apply {
                    text = t.label
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    setTextColor(color(if (active) R.color.accent else R.color.on_surface))
                    setBackgroundResource(if (active) R.drawable.bg_pill_accent else R.drawable.bg_card_click)
                    layoutParams = LinearLayout.LayoutParams(0, dp(46), 1f).apply {
                        marginEnd = dp(10)
                    }
                    setOnClickListener { switchType(t) }
                }
                row.addView(chip)
            }
            if (rowTypes.size == 1) {
                row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            }
            grid.addView(row)
        }
    }

    private fun switchType(next: ProviderType) {
        if (next == type) return
        val prev = type
        type = next

        val baseText = binding.etBase.text.toString().trim()
        if (baseText.isBlank() || baseText == prev.defaultBase) binding.etBase.setText(next.defaultBase)

        val modelText = binding.etModel.text.toString().trim()
        if (modelText.isBlank() || modelText == prev.defaultModel) binding.etModel.setText(next.defaultModel)

        val nameText = binding.etName.text.toString().trim()
        if (nameText.isBlank() || nameText == prev.defaultName) {
            binding.etName.setText(if (existing == null) "" else next.defaultName)
        }
        binding.tvHint.text = next.hint
        renderTypes()
    }

    private fun buildProvider(): Provider? {
        val base = normalizeBase(binding.etBase.text.toString())
        val model = binding.etModel.text.toString().trim()
        if (base.isBlank() || model.isBlank()) {
            toast(getString(R.string.edit_required))
            return null
        }
        val name = binding.etName.text.toString().trim().ifBlank { type.defaultName }
        return (existing ?: Provider()).copy(
            type = type,
            name = name,
            baseUrl = base,
            model = model,
            apiKey = binding.etKey.text.toString().trim(),
            enabled = binding.swEnabled.isChecked
        )
    }

    private fun normalizeBase(raw: String): String {
        var url = raw.trim().trimEnd('/')
        if (url.endsWith("/chat/completions")) url = url.removeSuffix("/chat/completions")
        if (url.isBlank()) return ""
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            url = "https://$url"
        }
        return url
    }

    private fun save() {
        val provider = buildProvider() ?: return
        Prefs.upsertProvider(provider)
        if (Prefs.activeId().isBlank()) Prefs.setActiveId(provider.id)
        AccountCache.invalidate(provider.id)
        toast(getString(R.string.edit_saved))
        finish()
    }

    private fun test() {
        if (testing) return
        val provider = buildProvider() ?: return
        if (provider.apiKey.isBlank()) {
            toast(getString(R.string.toast_need_key))
            return
        }
        testing = true
        binding.btnTest.isEnabled = false
        binding.btnTest.setText(R.string.edit_testing)
        binding.tvTestResult.visibility = View.VISIBLE
        binding.tvTestResult.setTextColor(color(R.color.muted))
        binding.tvTestResult.text = getString(R.string.edit_testing)

        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val reply = AiClient.testConnection(provider)
                    val account = runCatching { AiClient.fetchAccount(provider) }.getOrNull()
                    reply to account
                }
            }
            testing = false
            binding.btnTest.isEnabled = true
            binding.btnTest.setText(R.string.edit_test)

            result.onSuccess { (reply, account) ->
                val extra = listOfNotNull(account?.userName?.let { "@$it" }, account?.balanceText)
                    .joinToString(" · ")
                val text = getString(R.string.edit_test_ok, reply) +
                    if (extra.isNotBlank()) "\n$extra" else ""
                binding.tvTestResult.setTextColor(color(R.color.success))
                binding.tvTestResult.text = text
            }.onFailure { e ->
                binding.tvTestResult.setTextColor(color(R.color.danger))
                binding.tvTestResult.text = getString(R.string.edit_test_fail, e.message ?: "未知错误")
            }
        }
    }

    private fun confirmDelete() {
        val current = existing ?: return
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.edit_delete_confirm)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.edit_delete) { _, _ ->
                Prefs.removeProvider(current.id)
                AccountCache.invalidate(current.id)
                finish()
            }
            .show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private fun color(res: Int) = ContextCompat.getColor(this, res)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
