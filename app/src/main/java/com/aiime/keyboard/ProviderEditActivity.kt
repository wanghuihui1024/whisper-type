package com.aiime.keyboard

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aiime.keyboard.ai.AccountCache
import com.aiime.keyboard.ai.AiClient
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.Provider
import com.aiime.keyboard.data.ProviderType
import com.aiime.keyboard.databinding.ActivityProviderEditBinding
import com.aiime.keyboard.ui.WebLink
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
        const val EXTRA_TYPE = "vendor_type"
    }

    private lateinit var binding: ActivityProviderEditBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var existing: Provider? = null
    private var type: ProviderType = ProviderType.DEEPSEEK
    private var testing = false

    private val pickVendor = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val name = result.data?.getStringExtra(VendorPickerActivity.EXTRA_TYPE) ?: return@registerForActivityResult
        switchType(ProviderType.of(name))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProviderEditBinding.inflate(layoutInflater)
        setContentView(binding.root)

        existing = intent.getStringExtra(EXTRA_ID)?.let { id ->
            Prefs.providers().firstOrNull { it.id == id }
        }

        val current = existing
        if (current != null) {
            type = current.type
            binding.title.setText(R.string.edit_title_edit)
            binding.btnDelete.visibility = if (current.builtin) View.GONE else View.VISIBLE
            binding.etName.setText(current.name)
            binding.etBase.setText(current.baseUrl)
            binding.etModel.setText(current.model)
            binding.etAsrModel.setText(current.asrModel)
            binding.etKey.setText(current.apiKey)
            binding.swEnabled.isChecked = current.enabled
        } else {
            type = ProviderType.of(intent.getStringExtra(EXTRA_TYPE) ?: ProviderType.DEEPSEEK.name)
            binding.title.setText(R.string.edit_title_new)
            binding.etName.setText("")
            binding.etBase.setText(type.defaultBase)
            binding.etModel.setText(type.defaultModel)
            binding.etAsrModel.setText(type.defaultAsrModel)
        }

        binding.btnBack.setOnClickListener { finish() }
        binding.btnSave.setOnClickListener { save() }
        binding.btnTest.setOnClickListener { test() }
        binding.btnDelete.setOnClickListener { confirmDelete() }
        binding.btnVendor.setOnClickListener { openVendorPicker() }

        applyType()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** 把当前 type 的默认地址/模型/说明/Key 规则刷到界面上。 */
    private fun applyType() {
        binding.tvVendor.text = type.label
        binding.tvVendorNote.text = if (type.free) {
            getString(R.string.vendor_free) + " · " + type.price.ifBlank { type.group.label }
        } else {
            getString(R.string.vendor_paid) + (if (type.price.isBlank()) "" else " · ${type.price}")
        }
        binding.tvHint.text = buildString {
            append(type.hint)
            if (existing?.builtin == true) append("\n\n" + getString(R.string.edit_builtin_locked))
        }
        binding.etBase.hint = type.defaultBase.ifBlank { "https://…" }
        binding.etModel.hint = type.defaultModel.ifBlank { "model-id" }
        binding.etAsrModel.hint = type.defaultAsrModel.ifBlank {
            "glm-asr-2512 / FunAudioLLM/SenseVoiceSmall"
        }
        binding.etKey.hint = if (type.keyOptional) {
            getString(R.string.edit_key_optional)
        } else {
            getString(R.string.edit_key_hint)
        }
        applyVendorLink()
    }

    /**
     * 「去哪儿拿 Key」这一行。
     *
     * 新用户卡在这一步最多：知道要填 Key，但不知道去哪注册、去哪买。
     * 所以链接直接摆在 Key 输入框下面，点开就是浏览器里的官网/控制台。
     */
    private fun applyVendorLink() {
        val url = type.linkUrl
        if (url.isBlank()) {
            binding.rowGetKey.visibility = View.GONE
            binding.tvGetKeyNote.visibility = View.GONE
            return
        }
        binding.rowGetKey.visibility = View.VISIBLE
        binding.tvGetKey.text = getString(R.string.edit_get_key_action, type.label)
        binding.rowGetKey.setOnClickListener { WebLink.open(this, url) }

        val host = type.siteHost
        if (host.isBlank()) {
            binding.tvGetKeyNote.visibility = View.GONE
        } else {
            binding.tvGetKeyNote.visibility = View.VISIBLE
            binding.tvGetKeyNote.text = getString(R.string.edit_get_key_note, host)
        }
    }

    private fun openVendorPicker() {
        val intent = Intent(this, VendorPickerActivity::class.java).apply {
            putExtra(VendorPickerActivity.EXTRA_SELECT, true)
            putExtra(VendorPickerActivity.EXTRA_CURRENT, this@ProviderEditActivity.type.name)
        }
        pickVendor.launch(intent)
    }

    private fun switchType(next: ProviderType) {
        if (next == type) return
        val prev = type
        type = next

        val baseText = binding.etBase.text.toString().trim()
        // 只有用户没改过默认值时才覆盖，避免把自定义地址冲掉
        if (baseText.isBlank() || baseText == prev.defaultBase) binding.etBase.setText(next.defaultBase)

        val modelText = binding.etModel.text.toString().trim()
        if (modelText.isBlank() || modelText == prev.defaultModel) binding.etModel.setText(next.defaultModel)

        val asrText = binding.etAsrModel.text.toString().trim()
        if (asrText.isBlank() || asrText == prev.defaultAsrModel) {
            binding.etAsrModel.setText(next.defaultAsrModel)
        }

        val nameText = binding.etName.text.toString().trim()
        if (nameText.isBlank() || nameText == prev.defaultName) {
            binding.etName.setText(if (existing == null) "" else next.defaultName)
        }
        applyType()
    }

    private fun buildProvider(): Provider? {
        val base = normalizeBase(binding.etBase.text.toString())
        val model = binding.etModel.text.toString().trim()
        if (base.isBlank() || model.isBlank()) {
            toast(getString(R.string.edit_required))
            return null
        }
        val name = binding.etName.text.toString().trim().ifBlank { type.defaultName }
        return (existing ?: Provider(builtin = false)).copy(
            type = type,
            name = name,
            baseUrl = base,
            model = model,
            apiKey = binding.etKey.text.toString().trim(),
            enabled = binding.swEnabled.isChecked,
            asrModel = binding.etAsrModel.text.toString().trim()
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
        // 第一个可用账号自动设为当前，省得用户再点一次
        if (Prefs.activeId().isBlank() || Prefs.providerById(Prefs.activeId())?.ready != true) {
            if (provider.ready) Prefs.setActiveId(provider.id)
        }
        AccountCache.invalidate(provider.id)
        toast(getString(R.string.edit_saved))
        finish()
    }

    private fun test() {
        if (testing) return
        val provider = buildProvider() ?: return
        if (provider.apiKey.isBlank() && !provider.type.keyOptional) {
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
        if (current.builtin) {
            toast(getString(R.string.edit_builtin_locked))
            return
        }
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
}
