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
        renderAi()
        renderContext()
        renderSystem()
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
