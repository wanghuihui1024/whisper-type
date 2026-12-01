package com.aiime.keyboard

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.aiime.keyboard.context.ScreenReaderService
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.Provider
import com.aiime.keyboard.databinding.ActivitySettingsBinding
import com.aiime.keyboard.ui.FormUi
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class SettingsActivity : AppCompatActivity() {

    private companion object {
        const val ACTION_ACCESSIBILITY_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"
    }

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        renderModel()
        renderAi()
        renderContext()
        renderSystem()
    }

    override fun onResume() {
        super.onResume()
        renderModel()
    }

    // region 模型选择

    private fun renderModel() {
        val c = binding.modelCard
        c.removeAllViews()

        val active = Prefs.activeProvider()
        val current = when {
            active == null -> getString(R.string.model_unconfigured)
            !active.ready -> "${active.name} · ${getString(R.string.model_unconfigured)}"
            else -> "${active.name} · ${active.model}"
        }
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.settings_model_current),
                current
            ) { showModelSwitch() }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.settings_model_pick),
                getString(R.string.settings_model_pick_sub)
            ) { startActivity(Intent(this, VendorPickerActivity::class.java)) }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.settings_model_manage),
                getString(R.string.settings_model_manage_sub)
            ) { startActivity(Intent(this, MainActivity::class.java)) }
        )
    }

    /** 已配置账号的单选列表：高亮 + 行尾对勾，不用原生 radio。 */
    private fun showModelSwitch() {
        val list = Prefs.providers()
        if (list.isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.model_switch_title)
                .setMessage(R.string.model_switch_empty)
                .setNegativeButton(R.string.dialog_cancel, null)
                .setPositiveButton(R.string.settings_model_pick) { _, _ ->
                    startActivity(Intent(this, VendorPickerActivity::class.java))
                }
                .show()
            return
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(2))
        }
        var dialog: androidx.appcompat.app.AlertDialog? = null

        list.forEach { p ->
            container.addView(modelRow(p) {
                Prefs.setActiveId(p.id)
                dialog?.dismiss()
                renderModel()
            })
        }
        container.addView(TextView(this).apply {
            text = getString(R.string.model_switch_note)
            textSize = 11f
            setTextColor(color(R.color.muted))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(10), dp(8), dp(10), dp(4))
        })

        val scroll = ScrollView(this).apply { addView(container) }
        dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.model_switch_title)
            .setView(scroll)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setNeutralButton(R.string.settings_model_pick) { _, _ ->
                startActivity(Intent(this, VendorPickerActivity::class.java))
            }
            .show()
    }

    private fun modelRow(provider: Provider, onClick: () -> Unit): View {
        val active = provider.id == Prefs.activeId()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(11), dp(12), dp(11))
            setBackgroundResource(if (active) R.drawable.bg_row_selected else R.drawable.bg_card_click)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
            isClickable = true
            setOnClickListener { onClick() }
        }

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(TextView(this).apply {
            text = provider.name
            textSize = 14f
            setTextColor(color(if (active) R.color.accent else R.color.on_surface))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        column.addView(TextView(this).apply {
            text = buildString {
                append(provider.model.ifBlank { "未填模型" })
                if (!provider.ready) append(" · 待配置")
                if (provider.builtin) append(" · 内置")
            }
            textSize = 10.5f
            setTextColor(color(if (active) R.color.accent else R.color.muted))
            setPadding(0, dp(3), 0, 0)
        })
        row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        row.addView(TextView(this).apply {
            text = if (active) "✓" else ""
            textSize = 15f
            setTextColor(color(if (active) R.color.accent else R.color.muted))
        })
        return row
    }

    // endregion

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

    private fun color(res: Int) = ContextCompat.getColor(this, res)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
