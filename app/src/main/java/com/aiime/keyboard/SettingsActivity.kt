package com.aiime.keyboard

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.appcompat.app.AppCompatActivity
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.databinding.ActivitySettingsBinding
import com.aiime.keyboard.context.ScreenReaderService
import com.aiime.keyboard.rime.RimeEngine
import com.aiime.keyboard.ui.FormUi
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.widget.Toast

class SettingsActivity : AppCompatActivity() {

    private companion object {
        const val ACTION_ACCESSIBILITY_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"

        /** 展示顺序：全拼 → 双拼 → 五笔；不在表里的方案排在后面。 */
        val SCHEMA_ORDER = listOf(
            "luna_pinyin",
            "double_pinyin",
            "double_pinyin_flypy",
            "double_pinyin_mspy",
            "double_pinyin_abc",
            "double_pinyin_pyjj",
            "double_pinyin_st",
            "wubi86"
        )

        val SCHEMA_HINT = mapOf(
            "luna_pinyin" to "全拼 · 拼音输入",
            "double_pinyin" to "双拼 · 自然码（搜狗双拼同键位）",
            "double_pinyin_flypy" to "双拼 · 小鹤",
            "double_pinyin_mspy" to "双拼 · 微软",
            "double_pinyin_abc" to "双拼 · 智能ABC",
            "double_pinyin_pyjj" to "双拼 · 拼音加加",
            "double_pinyin_st" to "双拼 · 四通",
            "wubi86" to "五笔 · 86 版"
        )
    }

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        renderScheme()
        renderAi()
        renderContext()
        renderSystem()
    }

    private fun renderScheme() {
        val c = binding.imeCard
        c.removeAllViews()
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.scheme_chinese_mode),
                getString(R.string.scheme_chinese_mode_sub),
                Prefs.chineseMode
            ) { on ->
                Prefs.chineseMode = on
                RimeEngine.setAscii(!on)
            }
        )
        c.addView(FormUi.divider(this))

        val schemas = RimeEngine.schemas()
        if (schemas.isEmpty()) {
            c.addView(
                FormUi.linkRow(
                    this,
                    getString(R.string.scheme_loading),
                    getString(R.string.scheme_loading_sub)
                ) {
                    RimeEngine.prepareAsync(this) { ok ->
                        runOnUiThread {
                            renderScheme()
                            if (!ok) toast(getString(R.string.scheme_loading))
                        }
                    }
                }
            )
            RimeEngine.prepareAsync(this) { ok -> if (ok) runOnUiThread { renderScheme() } }
            return
        }

        val current = RimeEngine.currentSchema().ifEmpty { Prefs.rimeSchema }
        val ordered = SCHEMA_ORDER.mapNotNull { id ->
            schemas.firstOrNull { it.first == id }?.let { id to it.second }
        } + schemas.filterNot { it.first in SCHEMA_ORDER }

        ordered.forEachIndexed { index, (id, name) ->
            if (index > 0) c.addView(FormUi.divider(this))
            c.addView(
                FormUi.choiceRow(
                    this,
                    name,
                    SCHEMA_HINT[id] ?: id,
                    id == current
                ) {
                    if (!RimeEngine.selectSchema(id)) {
                        toast(getString(R.string.scheme_loading))
                        return@choiceRow
                    }
                    Prefs.rimeSchema = id
                    renderScheme()
                    toast(getString(R.string.scheme_switched_toast, name))
                }
            )
        }
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun renderAi() {
        val c = binding.aiCard
        c.removeAllViews()
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_auto),
                getString(R.string.pref_auto_sub),
                Prefs.autoSuggest
            ) { Prefs.autoSuggest = it }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.optionRow(
                this,
                getString(R.string.pref_count),
                Prefs.COUNTS.map { getString(R.string.count_option, it) },
                Prefs.COUNTS.indexOf(Prefs.suggestCount)
            ) { index ->
                Prefs.suggestCount = Prefs.COUNTS[index]
                renderAi()
            }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.optionRow(
                this,
                getString(R.string.pref_tone),
                Prefs.TONES,
                Prefs.TONES.indexOf(Prefs.tone)
            ) { index ->
                Prefs.tone = Prefs.TONES[index]
                renderAi()
            }
        )
    }

    private fun renderContext() {
        val c = binding.ctxCard
        c.removeAllViews()
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_capture),
                getString(R.string.pref_capture_sub),
                Prefs.captureEnabled
            ) { Prefs.captureEnabled = it }
        )
    }

    private fun renderSystem() {
        val c = binding.sysCard
        c.removeAllViews()
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.settings_ime_settings),
                getString(R.string.settings_ime_settings_sub)
            ) {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.settings_acc_settings),
                getString(R.string.settings_acc_settings_sub)
            ) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.acc_guide_title)
                    .setMessage(R.string.acc_guide_body)
                    .setNegativeButton(R.string.dialog_cancel, null)
                    .setPositiveButton(R.string.acc_guide_go) { _, _ ->
                        val component = ComponentName(this, ScreenReaderService::class.java)
                        val detail = Intent(ACTION_ACCESSIBILITY_DETAILS).apply {
                            putExtra("android.provider.extra.COMPONENT_NAME", component.flattenToString())
                            putExtra(Intent.EXTRA_COMPONENT_NAME, component.flattenToString())
                        }
                        if (runCatching { startActivity(detail) }.isFailure) {
                            runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                        }
                    }
                    .show()
            }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.ime_action_switch),
                "${getString(R.string.main_title)} · ${getString(R.string.subtype_label)}"
            ) {
                val imm = getSystemService(InputMethodManager::class.java)
                runCatching { imm?.showInputMethodPicker() }
            }
        )
    }
}
