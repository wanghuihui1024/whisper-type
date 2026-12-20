package com.aiime.keyboard

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import com.aiime.keyboard.ai.AiClient
import com.aiime.keyboard.ai.OfflineAsr
import com.aiime.keyboard.context.ScreenReaderService
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.PhraseStore
import com.aiime.keyboard.data.Updater
import com.aiime.keyboard.data.UsageStats
import com.aiime.keyboard.data.Provider
import com.aiime.keyboard.data.ProviderType
import com.aiime.keyboard.databinding.ActivitySettingsBinding
import com.aiime.keyboard.rime.RimeEngine
import com.aiime.keyboard.theme.GlassStyle
import com.aiime.keyboard.theme.Skin
import com.aiime.keyboard.theme.SkinManager
import com.aiime.keyboard.theme.SkinPalette
import com.aiime.keyboard.theme.SkinDrawables
import com.aiime.keyboard.theme.Skins
import com.aiime.keyboard.ui.FormUi
import com.aiime.keyboard.ui.KeyFeedback
import com.aiime.keyboard.ui.KeySounds
import com.aiime.keyboard.ui.UpdatePrompt
import com.aiime.keyboard.ui.WebLink
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 键盘里语音入口配置不全时跳设置页，可以直接滚到对应卡片 */
const val EXTRA_SETTINGS_SCROLL_TO = "scroll_to"
const val SETTINGS_ANCHOR_AI = "ai"
const val SETTINGS_ANCHOR_MODEL = "model"
const val SETTINGS_ANCHOR_VOICE = "voice"
const val SETTINGS_ANCHOR_HW = "handwriting"
const val SETTINGS_ANCHOR_CONTEXT = "context"

class SettingsActivity : AppCompatActivity() {

    private companion object {

        /** 百度智能云 OCR 控制台：手写识别用的 API Key / Secret Key 在这里拿。 */
        const val HW_CONSOLE_URL = "https://console.bce.baidu.com/ai-engine/old/#/ai/ocr/overview/index"

        /** 展示顺序：全拼 → 双拼 → 五笔；不在表里的方案排在后面。 */
        val SCHEMA_ORDER = listOf(
            "luna_pinyin",
            "t9_pinyin",
            "double_pinyin",
            "double_pinyin_sogou",
            "double_pinyin_ziguang",
            "double_pinyin_flypy",
            "double_pinyin_mspy",
            "double_pinyin_abc",
            "double_pinyin_pyjj",
            "double_pinyin_st",
            "wubi86",
            "wubi98",
            "wubi_pinyin",
            "t9_wubi"
        )

        const val SCHEMA_GROUP_PINYIN = "全拼"
        const val SCHEMA_GROUP_SHUANGPIN = "双拼"
        const val SCHEMA_GROUP_WUBI = "五笔"
        const val SCHEMA_GROUP_OTHER = "其他"

        val SCHEMA_HINT = mapOf(
            "luna_pinyin" to "26 键全拼，键位就是标准拼音",
            "double_pinyin" to "自然码键位，和搜狗双拼只差 ing 与 ü 两个键",
            "double_pinyin_sogou" to "搜狗键位：ing 在分号键，ü 在 Y 键",
            "double_pinyin_ziguang" to "紫光（华宇）键位",
            "double_pinyin_flypy" to "小鹤键位，双拼用户最多",
            "double_pinyin_mspy" to "微软键位",
            "double_pinyin_abc" to "智能ABC 键位",
            "double_pinyin_pyjj" to "拼音加加键位",
            "double_pinyin_st" to "四通键位",
            "wubi86" to "五笔字型 86 版，按字形拆字",
            "wubi98" to "五笔字型 98 版，字根做了调整",
            "wubi_pinyin" to "五笔 86 打不出来时按 ` 转拼音",
            "t9_pinyin" to "9 键九宫格：2-9 每格一组字母，候选区显示拼音；选中后键盘同步变九宫格",
            "t9_wubi" to "9 键九宫格：2-9 对应五笔字母，按数字选字；选中后键盘同步变九宫格"
        )
    }

    private lateinit var binding: ActivitySettingsBinding

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** 展开的输入方案分组；默认只展开当前方案所在组 */
    private val expandedGroups = mutableSetOf<String>()

    /** 音色列表默认收起，避免把「按键反馈」卡片撑得太长 */
    private var soundExpanded = false

    /** 离线模型下载进度显示在模型行的副标题上，不必每次重绘整张卡片 */
    private var offlineModelSubtitle: TextView? = null
    private var offlineProgress = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // targetSdk 35 起系统强制 edge-to-edge：状态栏/导航栏颜色 API 失效，
        // 根布局背景会自动铺到系统栏后面。这里给根补上系统栏 insets padding，
        // 避免顶部标题、底部内容被系统栏遮挡；低版本系统仍走 statusBarColor，行为不变。
        if (Build.VERSION.SDK_INT >= 35) {
            ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                v.setPadding(v.paddingLeft, bars.top, v.paddingRight, v.paddingBottom)
                insets
            }
        }
        // 页面底色比卡片深一层，状态栏/导航栏跟着走，避免顶部出现一条白带
        val pageBg = ContextCompat.getColor(this, R.color.page_bg)
        window.statusBarColor = pageBg
        window.navigationBarColor = pageBg

        binding.btnBack.setOnClickListener { finish() }
        // 关于里的版本号跟上面「版本 x.y.z」同源，避免两处对不上
        binding.tvAbout.text = getString(R.string.settings_about_text, BuildConfig.VERSION_NAME)
        renderModel()
        renderAppearance()
        renderScheme()
        renderFeedback()
        renderHandwriting()
        renderVoice()
        installOfflineAsrCallbacks()
        renderAsk()
        renderAi()
        renderPredict()
        renderContext()
        renderSystem()

        when (intent.getStringExtra(EXTRA_SETTINGS_SCROLL_TO)) {
            SETTINGS_ANCHOR_AI -> scrollToSection(binding.sectionAi, binding.aiCard)
            SETTINGS_ANCHOR_MODEL -> scrollToSection(binding.sectionModel, binding.modelCard)
            SETTINGS_ANCHOR_VOICE -> scrollToSection(binding.sectionVoice, binding.voiceCard)
            SETTINGS_ANCHOR_HW -> scrollToSection(binding.sectionHandwriting, binding.hwCard)
            SETTINGS_ANCHOR_CONTEXT -> scrollToSection(binding.sectionContext, binding.ctxCard)
            else -> Unit
        }
    }

    /**
     * 滚到某个分区：把分区标题露出来，而不是只让卡片贴屏幕顶。
     *
     * 两个跨机型的坑都在这里收拾：
     * 1. 卡片内容是代码里动态填的，onCreate 里 post 一次很可能抢在首次 layout 前，
     *    量到的 top=0，等于没滚（机型/系统版本不同，时序胜负不稳定）。
     *    用 doOnPreDraw 保证量的时候已经排完版，另设延时兜底防极端情况。
     * 2. 不写死滚多少像素。目标是分区标题自身——标题自带 32dp 上边距，
     *    任何分辨率/密度滚出来都是「标题 + 提示行 + 卡片」的同一套内容。
     */
    private fun scrollToSection(title: View, card: View) {
        val scroll = binding.scroll
        fun go() {
            val top = if (title.height > 0) title.top else card.top
            scroll.smoothScrollTo(0, (top - dp(8)).coerceAtLeast(0))
        }
        title.doOnPreDraw { go() }
        // 兜底：首屏绘制没触发的极端情况，延时补一次（重复滚到同一目标无害）
        scroll.postDelayed({ go() }, 300)
    }

    override fun onResume() {
        super.onResume()
        renderModel()
        UpdatePrompt.resumePendingInstall(this)
    }

    override fun onDestroy() {
        OfflineAsr.onProgress = null
        OfflineAsr.onFinished = null
        scope.cancel()
        super.onDestroy()
    }

    /** 模型下载可能发生在离开设置页之后，回调挂在 Application 上，回到页面时重绘即可 */
    private fun installOfflineAsrCallbacks() {
        OfflineAsr.onProgress = { percent, name ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                offlineProgress = percent
                offlineModelSubtitle?.text = getString(R.string.voice_model_downloading, percent.coerceAtLeast(0))
            }
        }
        OfflineAsr.onFinished = { ok, message ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                renderVoice()
                if (ok) {
                    Toast.makeText(this, R.string.voice_offline_download_done, Toast.LENGTH_SHORT).show()
                } else if (message.isNotBlank()) {
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** 从 linkRow 里取出副标题 TextView，用于原地刷新下载百分比 */
    private fun subtitleIn(row: View): TextView? =
        (((row as? LinearLayout)?.getChildAt(0) as? LinearLayout)?.getChildAt(1) as? TextView)

    // region 模型选择

    private fun renderModel() {
        val c = binding.modelCard
        c.removeAllViews()

        val active = Prefs.activeProvider()
        bindWarn(binding.modelWarn, active == null || !active.ready) { showModelSwitch() }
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
                append(provider.model.ifBlank { getString(R.string.model_field_unset) })
                if (!provider.ready) append(" · ").append(getString(R.string.account_pending))
                if (provider.builtin) append(" · ").append(getString(R.string.model_builtin))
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


    // region 外观（皮肤 + 明暗模式）

    private fun renderAppearance() {
        val c = binding.themeCard
        c.removeAllViews()

        // 键盘高度：手小 / 单手时调低一档，拇指不用再往上够。
        // 只改字母行高，候选栏和底行不动，输入法窗口下一次弹出时生效。
        c.addView(
            FormUi.sliderRow(
                this,
                getString(R.string.pref_keyboard_height),
                Prefs.keyboardHeightPct,
                min = 80,
                max = 120,
                format = { "$it%" }
            ) { Prefs.keyboardHeightPct = it }
        )
        c.addView(
            FormUi.label(this, getString(R.string.pref_keyboard_height_sub), 11f, R.color.muted).apply {
                setPadding(FormUi.dp(this@SettingsActivity, 16), 0, FormUi.dp(this@SettingsActivity, 16), FormUi.dp(this@SettingsActivity, 10))
            }
        )
        c.addView(FormUi.divider(this))

        val selected = when (SkinManager.mode()) {
            SkinManager.MODE_LIGHT -> 1
            SkinManager.MODE_DARK -> 2
            else -> 0
        }
        c.addView(
            FormUi.optionRow(
                this,
                getString(R.string.settings_theme_mode),
                listOf(
                    getString(R.string.theme_mode_auto),
                    getString(R.string.theme_mode_light),
                    getString(R.string.theme_mode_dark)
                ),
                selected
            ) { index ->
                SkinManager.setMode(
                    when (index) {
                        1 -> SkinManager.MODE_LIGHT
                        2 -> SkinManager.MODE_DARK
                        else -> SkinManager.MODE_AUTO
                    }
                )
                // 魅族等 ROM 的夜间模式会在渲染层压暗整个窗口（应用内取到的颜色仍是纯白），
                // 这种情况下「白天」被系统盖掉，只能提示用户去系统侧关
                if (index == 1 && SkinManager.systemDark() && forcesDarkRendering()) {
                    Toast.makeText(
                        applicationContext,
                        R.string.theme_forced_dark_hint,
                        Toast.LENGTH_LONG
                    ).show()
                }
                // 夜间模式由 AppCompat 接管，Activity 会自行重建；这里先把选中态刷对
                renderAppearance()
            }
        )
        c.addView(FormUi.divider(this))
        c.addView(skinRow())
    }

    /** 已知会在渲染层强制压暗窗口的 ROM：应用里取到的颜色仍是纯白，屏幕上却是黑的。 */
    private fun forcesDarkRendering(): Boolean {
        val tag = "${android.os.Build.MANUFACTURER} ${android.os.Build.BRAND}".lowercase()
        return tag.contains("meizu") || tag.contains("flyme")
    }

    /** 皮肤行：左边一块小样，右边名字 + 当前模式，点开选择器。 */
    private fun skinRow(): View {
        val skin = SkinManager.skin()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(14), dp(12))
            isClickable = true
            setOnClickListener { showSkinPicker() }
        }
        row.addView(
            skinPreview(skin),
            LinearLayout.LayoutParams(dp(84), dp(56)).apply { marginEnd = dp(12) }
        )
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(
            FormUi.label(this@SettingsActivity, getString(R.string.settings_skin), 14f, R.color.on_surface)
        )
        column.addView(
            FormUi.label(
                this@SettingsActivity,
                buildString {
                    skin.family?.let { append(it).append(" · ") }
                    append(skin.name).append(" · ").append(SkinManager.modeLabel(this@SettingsActivity))
                },
                11f,
                R.color.muted
            ).apply { setPadding(0, dp(3), 0, 0) }
        )
        row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(FormUi.label(this, "›", 20f, R.color.muted))
        return row
    }

    private fun showSkinPicker() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(2))
        }
        var dialog: androidx.appcompat.app.AlertDialog? = null
        val current = SkinManager.skin().id

        var lastFamily: String? = null
        Skins.ALL.forEach { skin ->
            val active = skin.id == current
            // 同一组（如「液态玻璃」）只在第一项前面插一次组标题，子皮肤缩进排在下面
            if (skin.family != null && skin.family != lastFamily) {
                val count = Skins.ALL.count { it.family == skin.family }
                container.addView(
                    FormUi.label(
                        this@SettingsActivity,
                        "${skin.family} · $count 款子皮肤",
                        11f,
                        R.color.muted
                    ).apply {
                        letterSpacing = 0.08f
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setPadding(dp(12), dp(10), dp(12), dp(4))
                    }
                )
            }
            lastFamily = skin.family
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(if (skin.family != null) 20 else 12), dp(9), dp(12), dp(9))
                setBackgroundResource(if (active) R.drawable.bg_row_selected else R.drawable.bg_card_click)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                isClickable = true
                setOnClickListener {
                    SkinManager.setSkin(skin.id)
                    dialog?.dismiss()
                    renderAppearance()
                    toast(getString(R.string.skin_applied, skin.name))
                }
            }
            row.addView(
                skinPreview(skin),
                LinearLayout.LayoutParams(dp(72), dp(48)).apply { marginEnd = dp(12) }
            )
            val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            column.addView(
                FormUi.label(
                    this@SettingsActivity,
                    skin.name,
                    14f,
                    if (active) R.color.accent else R.color.on_surface
                ).apply { typeface = android.graphics.Typeface.DEFAULT_BOLD }
            )
            column.addView(
                FormUi.label(this@SettingsActivity, skin.tagline, 11f, R.color.muted).apply {
                    setPadding(0, dp(3), 0, 0)
                }
            )
            row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(FormUi.label(this, if (active) "✓" else "", 15f, R.color.accent))
            container.addView(row)
        }
        container.addView(
            FormUi.label(this, getString(R.string.skin_picker_note), 11f, R.color.muted).apply {
                setPadding(dp(10), dp(6), dp(10), dp(4))
                setLineSpacing(dp(2).toFloat(), 1f)
            }
        )

        dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.skin_picker_title)
            .setView(ScrollView(this).apply { addView(container) })
            .setNegativeButton(R.string.dialog_close, null)
            .show()
    }

    /** 小样：顶上一条候选栏 + 两排按键，最后一格用强调色，配色一眼能看出来。 */
    private fun skinPreview(skin: Skin): View {
        val p: SkinPalette = skin.palette(SkinManager.isDark())
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            // 玻璃皮肤的小样也要能看出「雾面 + 流光」，否则选择器里只是一块浅灰
            background = when {
                // 透明款本身几乎不上色，得先垫一张「底下的应用」，不然小样等于空白
                p.glass == GlassStyle.CLEAR -> LayerDrawable(
                    arrayOf(
                        GradientDrawable(
                            GradientDrawable.Orientation.TL_BR,
                            intArrayOf(0xFF8FC7FF.toInt(), 0xFFB9A0FF.toInt(), 0xFFFFC1A8.toInt())
                        ).apply { cornerRadius = dp(10).toFloat() },
                        SkinDrawables.keyboardBg(p, 10f, roundAll = true)
                    )
                )
                p.glass != GlassStyle.NONE -> SkinDrawables.keyboardBg(p, 10f, roundAll = true)
                else -> roundBg(p.surface, 10f, p.stroke)
            }
        }
        box.addView(View(this).apply {
            // 候选栏那条：玻璃皮肤本来就是半透明白，直接铺色就够
            background = roundBg(p.surfaceVariant, 3f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(7)
            )
        })
        repeat(2) { rowIndex ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply { topMargin = dp(4) }
            }
            repeat(4) { i ->
                val accent = rowIndex == 1 && i == 3
                row.addView(View(this).apply {
                    background = SkinDrawables.keyFlat(p, 3f, accent)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                        .apply { marginEnd = if (i == 3) 0 else dp(3) }
                })
            }
            box.addView(row)
        }
        return box
    }

    private fun roundBg(color: Int, radiusDp: Float, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(radiusDp.toInt()).toFloat()
            setColor(color)
            if (stroke != null) setStroke(1, stroke)
        }

    // endregion

    // region 按键反馈（声音 + 震动）
    private fun renderFeedback() {
        val c = binding.feedCard
        c.removeAllViews()

        val volText = { v: Int ->
            if (v <= 0) getString(R.string.pref_key_mute) else getString(R.string.pref_key_percent, v)
        }

        // 拖到 0 = 关，拖离 0 = 重新开。走静默同步，不打断正在拖的滑条
        val syncSwitch = { row: View?, on: Boolean, set: (Boolean) -> Unit ->
            set(on)
            if (row != null) FormUi.setCheckedSilent(row, on)
        }
        var soundSwitch: View? = null
        var hapticSwitch: View? = null

        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_key_sound),
                getString(R.string.pref_key_sound_sub),
                Prefs.keySoundEnabled
            ) {
                Prefs.keySoundEnabled = it
                renderFeedback()
                if (it) KeyFeedback.playSound(this)
            }.also { soundSwitch = it }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.sliderRow(
                this,
                getString(R.string.pref_key_sound_level),
                Prefs.keySoundVolume,
                format = volText
            ) { v ->
                // 拖到哪儿存到哪儿，同时立刻发声，强弱当场就能听出来
                Prefs.keySoundVolume = v
                syncSwitch(soundSwitch, v > 0) { Prefs.keySoundEnabled = it }
                if (v > 0) KeyFeedback.playSound(this)
            }
        )
        // 音色列表：默认收起，点开才铺满全部音色；选中即试听，关着按键音也能听
        c.addView(FormUi.divider(this))
        val currentSound = KeySounds.find(Prefs.keySoundStyle)
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.pref_key_style),
                getString(R.string.pref_key_style_current, getString(currentSound.labelRes)),
                // 展开 = 箭头朝下，收起 = 箭头朝右，和输入方案分组的三角一致
                arrow = if (soundExpanded) "▾" else "›"
            ) {
                soundExpanded = !soundExpanded
                renderFeedback()
            }
        )
        if (soundExpanded) {
            c.addView(
                FormUi.label(this, getString(R.string.pref_key_style_hint), 11f, R.color.muted).apply {
                    setPadding(dp(16), 0, dp(16), dp(6))
                }
            )
            KeySounds.ALL.forEach { sound ->
                c.addView(FormUi.divider(this))
                c.addView(
                    FormUi.choiceRow(
                        this,
                        getString(sound.labelRes),
                        getString(sound.subRes),
                        sound.id == currentSound.id
                    ) {
                        Prefs.keySoundStyle = sound.id
                        KeyFeedback.preview(this, sound.id)
                        renderFeedback()
                    }
                )
            }
        }
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_key_haptic),
                getString(R.string.pref_key_haptic_sub),
                Prefs.keyHapticEnabled
            ) {
                Prefs.keyHapticEnabled = it
                renderFeedback()
                if (it) KeyFeedback.vibrate(this)
            }.also { hapticSwitch = it }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.sliderRow(
                this,
                getString(R.string.pref_key_haptic_level),
                Prefs.keyHapticStrength,
                format = volText
            ) { v ->
                Prefs.keyHapticStrength = v
                syncSwitch(hapticSwitch, v > 0) { Prefs.keyHapticEnabled = it }
                if (v > 0) KeyFeedback.vibrate(this)
            }
        )
        // 没马达的设备怎么调都不会有感觉，直接说清楚，别让用户以为是设置没生效
        if (!KeyFeedback.hasVibrator(this)) {
            c.addView(FormUi.divider(this))
            c.addView(
                FormUi.label(this, getString(R.string.pref_key_no_vibrator), 11f, R.color.muted).apply {
                    setPadding(dp(16), dp(10), dp(16), dp(12))
                    setLineSpacing(dp(2).toFloat(), 1f)
                }
            )
        }
    }

    // endregion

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

        // 按输入法类型分组，顺序固定：全拼 → 双拼 → 五笔 → 其他
        val groups = linkedMapOf<String, MutableList<Pair<String, String>>>()
        listOf(SCHEMA_GROUP_PINYIN, SCHEMA_GROUP_SHUANGPIN, SCHEMA_GROUP_WUBI, SCHEMA_GROUP_OTHER)
            .forEach { groups[it] = mutableListOf() }
        ordered.forEach { pair -> groups.getOrPut(groupOf(pair.first)) { mutableListOf() }.add(pair) }

        var firstGroup = true
        val currentGroup = groupOf(current)
        if (expandedGroups.isEmpty()) expandedGroups += currentGroup

        groups.forEach { (title, items) ->
            if (items.isEmpty()) return@forEach
            // 组间补分隔线，否则组标题看起来像上一组的附属内容
            if (!firstGroup) c.addView(FormUi.divider(this))
            val expanded = title in expandedGroups
            c.addView(
                groupHeader(title, items.size, expanded, firstGroup) {
                    if (expanded) expandedGroups -= title else expandedGroups += title
                    renderScheme()
                }
            )
            firstGroup = false
            if (!expanded) return@forEach
            items.forEachIndexed { index, (id, name) ->
                if (index > 0) c.addView(FormUi.divider(this))
                c.addView(
                    FormUi.choiceRow(
                        this,
                        name,
                        SCHEMA_HINT[id] ?: id,
                        id == current
                    ) {
                        val previous = RimeEngine.currentSchema()
                        if (!RimeEngine.selectSchema(id)) {
                            toast(getString(R.string.scheme_loading))
                            return@choiceRow
                        }
                        if (id.startsWith("t9") && !previous.startsWith("t9") && previous.isNotEmpty()) {
                            Prefs.schemaBeforeT9 = previous
                        }
                        applyLayoutForSchema(id)
                        Prefs.rimeSchema = id
                        renderScheme()
                        toast(getString(R.string.scheme_switched_toast, name))
                    }
                )
            }
        }
    }

    private fun groupOf(id: String): String = when {
        id.startsWith("double_pinyin") -> SCHEMA_GROUP_SHUANGPIN
        id == "t9_pinyin" -> SCHEMA_GROUP_PINYIN
        id == "t9_wubi" -> SCHEMA_GROUP_WUBI
        id.startsWith("wubi") -> SCHEMA_GROUP_WUBI
        id == "luna_pinyin" -> SCHEMA_GROUP_PINYIN
        else -> SCHEMA_GROUP_OTHER
    }

    /** 方案决定布局：九宫格家族用九键，其它一律全键盘，避免两处设置互相顶。 */
    private fun applyLayoutForSchema(id: String) {
        Prefs.keyboardLayout = when (id) {
            "t9_pinyin" -> Prefs.LAYOUT_T9
            "t9_wubi" -> Prefs.LAYOUT_T9_WUBI
            else -> Prefs.LAYOUT_QWERTY
        }
    }

    /** 组标题：小字 + 数量 + 展开箭头，整行可点。 */
    private fun groupHeader(
        title: String,
        count: Int,
        expanded: Boolean,
        first: Boolean,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), if (first) dp(12) else dp(18), dp(16), dp(8))
            isClickable = true
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 11f
            letterSpacing = 0.1f
            setTextColor(color(R.color.muted))
        })
        row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(TextView(this).apply {
            text = "$count · ${if (expanded) "▾" else "▸"}"
            textSize = 11f
            setTextColor(color(R.color.muted))
        })
        return row
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun renderHandwriting() {
        val c = binding.hwCard
        c.removeAllViews()
        val baiduReady = Prefs.handwritingAk.isNotBlank() && Prefs.handwritingSk.isNotBlank()
        val zhipuReady = Prefs.activeProvider()?.let {
            it.ready && it.apiKey.isNotBlank() &&
                (it.type == ProviderType.ZHIPU || it.baseUrl.contains("bigmodel.cn", ignoreCase = true))
        } == true
        bindWarn(binding.hwWarn, !baiduReady && !zhipuReady) { WebLink.open(this, HW_CONSOLE_URL) }
        c.addView(FormUi.textRow(this, getString(R.string.hw_ak), Prefs.handwritingAk) {
            Prefs.handwritingAk = it
            renderHandwriting()
        })
        c.addView(FormUi.divider(this))
        c.addView(FormUi.textRow(this, getString(R.string.hw_sk), Prefs.handwritingSk) {
            Prefs.handwritingSk = it
            renderHandwriting()
        })
        // 新人卡在「去哪拿 Key」这一步，所以链接直接摆进卡片，点开就是浏览器里的百度智能云控制台
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.hw_get_key),
                getString(R.string.hw_get_key_sub)
            ) { WebLink.open(this, HW_CONSOLE_URL) }
        )
    }

    /**
     * 分组标题下的前置提示：缺条件才显示，点一下直接去补。
     * 这些「缺了就不工作」的前提原本只在卡片里留一行字，要滚到底才看见，等于没提示。
     */
    private fun bindWarn(view: TextView, missing: Boolean, onFix: () -> Unit) {
        view.visibility = if (missing) View.VISIBLE else View.GONE
        view.setOnClickListener(if (missing) View.OnClickListener { onFix() } else null)
    }

    /** 语音输入：识别语言、翻译、纠错、ASR 模型。只作用于语音这一路，与回复生成无关。 */
    private fun renderVoice() {
        val c = binding.voiceCard
        c.removeAllViews()
        val asrProv = Prefs.asrProvider() ?: Prefs.activeProvider()
        val offline = Prefs.asrEngine == Prefs.ASR_ENGINE_OFFLINE
        // 离线引擎不看账号，别再显示「当前账号没配语音模型」那条红色提示
        bindWarn(binding.voiceWarn, !offline && asrProv?.asrModelName.isNullOrBlank()) {
            showVoiceModelSetup(asrProv)
        }

        // 引擎选择：离线 = handy 那种本机 Whisper，不需要任何账号
        c.addView(
            FormUi.optionRow(
                this,
                getString(R.string.pref_voice_engine),
                listOf(getString(R.string.voice_engine_online), getString(R.string.voice_engine_offline)),
                if (offline) 1 else 0
            ) { index ->
                Prefs.asrEngine = if (index == 1) Prefs.ASR_ENGINE_OFFLINE else Prefs.ASR_ENGINE_ONLINE
                renderVoice()
            }
        )
        c.addView(
            FormUi.label(
                this,
                getString(if (offline) R.string.voice_engine_offline_sub else R.string.voice_engine_online_sub),
                11f, R.color.muted
            ).apply {
                setPadding(
                    FormUi.dp(this@SettingsActivity, 16), 0,
                    FormUi.dp(this@SettingsActivity, 16), FormUi.dp(this@SettingsActivity, 10)
                )
            }
        )
        c.addView(FormUi.divider(this))

        // 离线模型：下载到私有目录，支持断点续传；已就绪时可删除腾空间
        val hasPartial = OfflineAsr.modelDir(this).listFiles()?.any { it.length() > 0 } == true
        val modelSub = when {
            OfflineAsr.isDownloading() -> getString(R.string.voice_model_downloading, offlineProgress)
            OfflineAsr.isReady(this) -> getString(R.string.voice_model_ready)
            hasPartial -> getString(R.string.voice_model_bad)
            else -> getString(R.string.voice_model_not_downloaded)
        }
        val modelRow = FormUi.linkRow(this, getString(R.string.pref_voice_offline_model), modelSub) {
            when {
                OfflineAsr.isDownloading() -> {
                    OfflineAsr.cancelDownload()
                    Toast.makeText(this, R.string.voice_offline_download_cancel, Toast.LENGTH_SHORT).show()
                    renderVoice()
                }
                OfflineAsr.isReady(this) -> {
                    MaterialAlertDialogBuilder(this)
                        .setMessage(R.string.voice_offline_delete_confirm)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            OfflineAsr.delete(this)
                            renderVoice()
                        }
                        .show()
                }
                else -> {
                    offlineProgress = 0
                    OfflineAsr.download(this)
                    renderVoice()
                }
            }
        }
        offlineModelSubtitle = subtitleIn(modelRow)
        c.addView(modelRow)
        c.addView(FormUi.divider(this))

        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_voice_translate),
                "${getString(R.string.pref_voice_translate_sub)} · ${Prefs.voiceTranslateTarget}",
                Prefs.voiceTranslateEnabled
            ) {
                Prefs.voiceTranslateEnabled = it
                // 翻译与纠错互斥（识别后只走一条后处理），开关联动靠重渲染
                renderVoice()
            }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.pref_voice_translate_target),
                Prefs.voiceTranslateTarget
            ) {
                val langs = arrayOf("英语", "日语", "韩语", "繁体中文")
                val checked = langs.indexOf(Prefs.voiceTranslateTarget).coerceAtLeast(0)
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.pref_voice_translate_target)
                    .setSingleChoiceItems(langs, checked) { d, which ->
                        Prefs.voiceTranslateTarget = langs[which]
                        renderVoice()
                        d.dismiss()
                    }
                    .show()
            }
        )
        c.addView(FormUi.divider(this))
        // 识别语言/方言：auto 交给模型自动判断，指定后随请求带上 language
        val langLabel = when (Prefs.voiceLanguage) {
            "zh" -> "普通话"
            "yue" -> "粤语"
            "en" -> "英语"
            "ja" -> "日语"
            "ko" -> "韩语"
            else -> "自动识别"
        }
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.pref_voice_language),
                langLabel
            ) {
                val labels = arrayOf("自动识别", "普通话", "粤语", "英语", "日语", "韩语")
                val codes = arrayOf("auto", "zh", "yue", "en", "ja", "ko")
                val checked = codes.indexOf(Prefs.voiceLanguage).coerceAtLeast(0)
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.pref_voice_language)
                    .setSingleChoiceItems(labels, checked) { d, which ->
                        Prefs.voiceLanguage = codes[which]
                        renderVoice()
                        d.dismiss()
                    }
                    .show()
            }
        )
        // 翻译开启时识别结果会被直接改写，整理 / 备选 / 纠错都没机会出来，相关行统一置灰
        val translateOn = Prefs.voiceTranslateEnabled
        c.addView(FormUi.divider(this))
        // 语音整理强度：原话只补标点、标准改错字去口水、精简压成成稿
        c.addView(
            FormUi.optionRow(
                this,
                getString(R.string.pref_voice_level),
                listOf(
                    getString(R.string.voice_level_raw),
                    getString(R.string.voice_level_standard),
                    getString(R.string.voice_level_tight)
                ),
                Prefs.VOICE_LEVELS.indexOf(Prefs.voiceLevel).coerceAtLeast(0)
            ) { index ->
                Prefs.voiceLevel = Prefs.VOICE_LEVELS[index]
                renderVoice()
            }
        )
        c.addView(
            FormUi.label(this, getString(R.string.pref_voice_level_sub), 11f, R.color.muted).apply {
                setPadding(
                    FormUi.dp(this@SettingsActivity, 16), 0,
                    FormUi.dp(this@SettingsActivity, 16), FormUi.dp(this@SettingsActivity, 10)
                )
            }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_space_hold),
                getString(R.string.pref_space_hold_sub),
                Prefs.spaceHoldTalk
            ) { Prefs.spaceHoldTalk = it }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_voice_autosend),
                getString(R.string.pref_voice_autosend_sub),
                Prefs.voiceAutoSend,
                enabled = !translateOn
            ) {
                Prefs.voiceAutoSend = it
                renderVoice()
            }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_voice_alt),
                getString(R.string.pref_voice_alt_sub),
                Prefs.voiceReplyAlt,
                enabled = !translateOn && !Prefs.voiceAutoSend
            ) { Prefs.voiceReplyAlt = it }
        )
        // 翻译开启时识别结果会被直接改写，纠错候选就没机会出来，所以这一行置灰
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_voice_fix),
                getString(
                    if (translateOn) R.string.pref_voice_fix_disabled
                    else R.string.pref_voice_fix_sub
                ),
                Prefs.voiceFixSuggest,
                enabled = !translateOn
            ) { Prefs.voiceFixSuggest = it }
        )
        // 热词纠错只作用于离线识别：在线识别本来就把热词带在请求里了
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_voice_hotword),
                getString(
                    if (offline) R.string.pref_voice_hotword_sub
                    else R.string.pref_voice_hotword_offline_only
                ),
                Prefs.voiceHotWordFix,
                enabled = offline && !translateOn
            ) { Prefs.voiceHotWordFix = it }
        )
        // 在线引擎才需要服务商的语音模型名；离线引擎只看本地模型是否就绪
        if (!offline) {
            // 语音识别模型快捷切换：不同模型准确率差别明显，方便当场对比
            val ap = asrProv
            val curAsr = ap?.asrModelName.orEmpty()
            c.addView(FormUi.divider(this))
            if (curAsr.isNotBlank()) {
                c.addView(
                    FormUi.linkRow(this, getString(R.string.pref_voice_model), curAsr) {
                        // 只列官方价格页标「免费」且在 /audio/transcriptions 上架的模型；
                        // TeleAI/TeleSpeechASR 已从模型列表下架，不再推荐
                        val opts = when (ap?.type) {
                            ProviderType.SILICON -> listOf(
                                "XingChenAGI/XingChenASR-V3.2",
                                "FunAudioLLM/SenseVoiceSmall"
                            )
                            ProviderType.ZHIPU -> listOf("glm-asr-2512")
                            else -> listOf(curAsr)
                        }
                        val checked = opts.indexOf(curAsr).coerceAtLeast(0)
                        MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.pref_voice_model)
                            .setSingleChoiceItems(opts.toTypedArray(), checked) { d, which ->
                                ap?.let { Prefs.upsertProvider(it.copy(asrModel = opts[which])) }
                                renderVoice()
                                d.dismiss()
                            }
                            .show()
                    }
                )
            } else {
                // 没配语音模型时留一条能点的行：否则用户不知道该去哪儿配，语音键只会一直报错
                c.addView(
                    FormUi.linkRow(
                        this,
                        getString(R.string.pref_voice_model),
                        getString(R.string.voice_model_unset)
                    ) { showVoiceModelSetup(ap) }
                )
            }
        }
    }

    /**
     * 问一下 AI：键盘里「工具 → 问一下 AI」那个入口的参数。
     *
     * 只放思考过程这一项。原来它挂在「回复生成」卡片第一行，但回复生成（读屏取上下文给候选）
     * 根本不走这个开关，只有问 AI 的对话才用它，位置和实际作用对不上。
     */
    private fun renderAsk() {
        val c = binding.askCard
        c.removeAllViews()
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_ask_thinking),
                getString(R.string.pref_ask_thinking_sub),
                Prefs.askShowThinking
            ) { Prefs.askShowThinking = it }
        )
        c.addView(FormUi.divider(this))
        val autoVision = Prefs.activeProvider()?.let { AiClient.visionModel(it) }.orEmpty()
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.pref_ask_vision_model),
                if (Prefs.askVisionModel.isBlank()) {
                    getString(R.string.pref_ask_vision_auto, autoVision)
                } else {
                    Prefs.askVisionModel
                }
            ) { showVisionModelSetup(autoVision) }
        )
    }

    /** 图片提问走视觉模型；留空自动按服务商选，手动填则覆盖。 */
    private fun showVisionModelSetup(auto: String) {
        val ctx = this
        val input = android.widget.EditText(ctx).apply {
            setText(Prefs.askVisionModel)
            setSingleLine()
            hint = auto.ifBlank { "glm-4v-flash" }
            setPadding(FormUi.dp(ctx, 16), FormUi.dp(ctx, 10),
                FormUi.dp(ctx, 16), FormUi.dp(ctx, 10))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pref_ask_vision_model)
            .setMessage(R.string.pref_ask_vision_model_sub)
            .setView(input)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                Prefs.askVisionModel = input.text.toString()
                renderAsk()
            }
            .show()
    }

    /** 回复生成：读屏取上下文后由 AI 给候选，下面这些参数只影响这一步。 */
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
        c.addView(FormUi.divider(this))
        // 读屏已经有包名，语气跟着应用走：邮件里别再「哈哈」，终端里别润色
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_scene_tone),
                getString(R.string.pref_scene_tone_sub),
                Prefs.sceneTone
            ) { Prefs.sceneTone = it }
        )
    }

    /**
     * 语音模型没配时的出口：要么在当前账号上补一个语音模型名，
     * 要么换成自带 ASR 的服务商。只写一行「未配置」，用户根本走不下去。
     */
    private fun showVoiceModelSetup(provider: Provider?) {
        if (provider == null) {
            startActivity(Intent(this, VendorPickerActivity::class.java))
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.voice_model_unset_title)
            .setMessage(getString(R.string.voice_model_unset_msg, provider.name))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setNeutralButton(R.string.voice_model_switch_vendor) { _, _ ->
                startActivity(Intent(this, VendorPickerActivity::class.java))
            }
            .setPositiveButton(R.string.voice_model_fill) { _, _ ->
                startActivity(
                    Intent(this, ProviderEditActivity::class.java)
                        .putExtra(ProviderEditActivity.EXTRA_ID, provider.id)
                )
            }
            .show()
    }

    private fun renderPredict() {
        val c = binding.predictCard
        c.removeAllViews()
        val counts = listOf(3, 4, 5, 6)
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_predict),
                getString(R.string.pref_predict_sub),
                Prefs.predictEnabled
            ) {
                Prefs.predictEnabled = it
                renderPredict()
            }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.optionRow(
                this,
                getString(R.string.pref_predict_count),
                counts.map { getString(R.string.count_option, it) },
                counts.indexOf(Prefs.predictCount)
            ) { index ->
                Prefs.predictCount = counts[index]
                renderPredict()
            }
        )
        c.addView(FormUi.divider(this))
        // 边打边补全会真的发请求，默认关；给个明确的开关，别让用户莫名多花 token
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_smart_compose),
                getString(R.string.pref_smart_compose_sub),
                Prefs.smartCompose
            ) {
                Prefs.smartCompose = it
                renderPredict()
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

    /**
     * 短语编辑：一行一条「编码 + 空格 + 文本」。
     * 用多行文本而不是列表 UI：改一批短语时打字最快。
     */
    private fun showPhraseEditor() {
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val input = android.widget.EditText(this).apply {
            setText(PhraseStore.all().joinToString("\n") { "${it.code} ${it.text}" })
            hint = getString(R.string.phrases_hint)
            minLines = 8
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        container.addView(input)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_phrases)
            .setView(container)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.phrases_save) { _, _ ->
                val list = input.text.toString().lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .mapNotNull { line ->
                        val parts = line.split(Regex("\\s+"), 2)
                        if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                            com.aiime.keyboard.data.Phrase(parts[0].lowercase(), parts[1])
                        } else null
                    }
                PhraseStore.save(list)
                android.widget.Toast.makeText(
                    this,
                    getString(R.string.phrases_saved, list.size),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            .show()
    }

    /** 备份与恢复：导出（加密文本）或导入（解密恢复）账号、短语、词库学习数据 */
    private fun showBackupDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.backup_title)
            .setItems(
                arrayOf(getString(R.string.backup_export), getString(R.string.backup_import))
            ) { _, which ->
                if (which == 0) showExportBackup() else showImportBackup()
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun showExportBackup() {
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val p1 = android.widget.EditText(this).apply {
            hint = getString(R.string.backup_password)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val p2 = android.widget.EditText(this).apply {
            hint = getString(R.string.backup_password_again)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        container.addView(p1)
        container.addView(p2)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.backup_export)
            .setView(container)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.backup_do) { _, _ ->
                val pw = p1.text.toString()
                if (pw.length < 6 || pw != p2.text.toString()) {
                    toast(getString(R.string.backup_pw_mismatch))
                    return@setPositiveButton
                }
                doExport(pw)
            }
            .show()
    }

    private fun doExport(password: String) {
        toast(getString(R.string.backup_exporting))
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { com.aiime.keyboard.data.BackupManager.export(this@SettingsActivity, password) }
            }
            result.onSuccess { payload ->
                val clip = getSystemService(android.content.ClipboardManager::class.java)
                clip?.setPrimaryClip(android.content.ClipData.newPlainText("AiImeBackup", payload))
                toast(getString(R.string.backup_copied))
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, payload)
                }
                runCatching {
                    startActivity(android.content.Intent.createChooser(send, getString(R.string.backup_share)))
                }
            }.onFailure { e ->
                toast(getString(R.string.backup_failed, e.message ?: e.javaClass.simpleName))
            }
        }
    }

    private fun showImportBackup() {
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val payload = android.widget.EditText(this).apply {
            hint = getString(R.string.backup_payload)
            minLines = 3
            // 备份文本通常几千字：不封顶的话 EditText 会按内容撑高，
            // 把对话框顶出屏幕，下面的密码框就被挤没了。封 5 行、内部滚动。
            maxLines = 5
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setHorizontallyScrolling(false)
            isVerticalScrollBarEnabled = true
            overScrollMode = android.view.View.OVER_SCROLL_ALWAYS
        }
        val p1 = android.widget.EditText(this).apply {
            hint = getString(R.string.backup_password)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        container.addView(payload)
        container.addView(p1)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.backup_import)
            .setView(container)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.backup_do) { _, _ ->
                val txt = payload.text.toString().trim()
                val pw = p1.text.toString()
                if (txt.isEmpty() || pw.isEmpty()) {
                    toast(getString(R.string.backup_need_input))
                    return@setPositiveButton
                }
                doImport(txt, pw)
            }
            .show()
    }

    private fun doImport(payload: String, password: String) {
        toast(getString(R.string.backup_importing))
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                com.aiime.keyboard.data.BackupManager.import(this@SettingsActivity, payload, password)
            }
            if (err == null) toast(getString(R.string.backup_import_ok)) else toast(err)
        }
    }

    /** 汇总各通道的调用次数与 token 消耗 */
    private fun buildStatsText(): String {
        val sb = StringBuilder()
        Prefs.providers().forEach { p ->
            val calls = UsageStats.calls(p.id)
            if (calls <= 0) return@forEach
            val tokens = UsageStats.tokens(p.id)
            sb.append(p.name).append("：").append(calls).append(" 次")
            if (tokens > 0) sb.append("，约 ").append(tokens).append(" tokens")
            val last = UsageStats.lastUsed(p.id)
            if (last > 0) {
                val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                sb.append("\n  最近：").append(fmt.format(java.util.Date(last)))
            }
            sb.append("\n")
        }
        if (sb.isEmpty()) sb.append(getString(R.string.stats_empty))
        return sb.toString().trim()
    }

    private fun renderSystem() {
        val c = binding.sysCard
        c.removeAllViews()
        // 剪贴板历史：默认只存内存，开了才加密落盘。放在系统组里，
        // 和「备份/隐私」这类影响数据的开关待在一起。
        c.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_clip_persist),
                getString(
                    if (Prefs.clipPersist) R.string.clip_persist_on
                    else R.string.pref_clip_persist_sub
                ),
                Prefs.clipPersist
            ) { on ->
                Prefs.clipPersist = on
                if (on) com.aiime.keyboard.data.ClipHistory.attach(this) else Prefs.clipHistoryRaw = ""
                renderSystem()
            }
        )
        c.addView(FormUi.divider(this))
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
                getString(R.string.settings_ime_trouble),
                getString(R.string.settings_ime_trouble_sub)
            ) { showTroubleDialog() }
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
                        ScreenReaderService.openSettings(this)
                    }
                    .show()
            }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.settings_phrases),
                getString(R.string.settings_phrases_sub)
            ) {
                showPhraseEditor()
            }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.settings_backup),
                getString(R.string.settings_backup_sub)
            ) {
                showBackupDialog()
            }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.settings_stats),
                getString(R.string.settings_stats_sub)
            ) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.settings_stats)
                    .setMessage(buildStatsText())
                    .setPositiveButton(R.string.privacy_ok, null)
                    .show()
            }
        )
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.settings_privacy),
                getString(R.string.settings_privacy_sub)
            ) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.privacy_title)
                    .setMessage(R.string.privacy_body)
                    .setPositiveButton(R.string.privacy_ok, null)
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
        c.addView(FormUi.divider(this))
        c.addView(
            FormUi.linkRow(
                this,
                getString(R.string.settings_version, BuildConfig.VERSION_NAME),
                getString(R.string.settings_version_sub)
            ) { checkUpdateManually() }
        )
    }

    /** 手动检查更新：有新版直接弹更新窗，没有就提示已是最新。 */
    private fun checkUpdateManually() {
        if (Updater.manifestUrl().isEmpty()) {
            toast(getString(R.string.update_no_source))
            return
        }
        toast(getString(R.string.update_checking))
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { Updater.checkForUpdate() } }
            result.onSuccess { info ->
                if (info == null) {
                    toast(getString(R.string.update_latest, BuildConfig.VERSION_NAME))
                } else {
                    Prefs.updateLastCheck = System.currentTimeMillis()
                    UpdatePrompt.show(this@SettingsActivity, info)
                }
            }.onFailure { e ->
                if (e is Updater.NoReleaseException) {
                    toast(getString(R.string.update_no_release))
                } else {
                    toast(getString(R.string.update_check_failed, e.message ?: ""))
                }
            }
        }
    }

    private fun color(res: Int) = ContextCompat.getColor(this, res)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** 国产 ROM 常把第三方输入法冻结，导致点输入框没反应；这里给出可执行的排查步骤。 */
    private fun showTroubleDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.trouble_title)
            .setMessage(R.string.trouble_body)
            .setNegativeButton(R.string.trouble_app_info) { _, _ ->
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = android.net.Uri.parse("package:$packageName")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { startActivity(intent) }
            }
            .setPositiveButton(R.string.trouble_ime_settings) { _, _ ->
                runCatching { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
            }
            .show()
    }
}
