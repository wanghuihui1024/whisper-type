package com.aiime.keyboard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.aiime.keyboard.ai.AccountCache
import com.aiime.keyboard.ai.AiClient
import com.aiime.keyboard.context.ScreenContextStore
import com.aiime.keyboard.context.ScreenReaderService
import com.aiime.keyboard.data.AccountInfo
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.Provider
import com.aiime.keyboard.data.ProviderType
import com.aiime.keyboard.data.Updater
import com.aiime.keyboard.data.UsageStats
import com.aiime.keyboard.databinding.ActivityMainBinding
import com.aiime.keyboard.rime.RimeEngine
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.aiime.keyboard.ui.FormUi
import com.aiime.keyboard.ui.UpdatePrompt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 键盘顶部更新条点进来时带这个标记：跳过节流，直接弹更新窗 */
const val EXTRA_OPEN_UPDATE = "open_update"

/** 「新版本已下载」的通知点进来时带这个标记：回到 App 直接续装 */
const val EXTRA_INSTALL_READY = "install_ready"

class MainActivity : AppCompatActivity() {
    private companion object {
        const val REQ_MIC = 1001
    }

    private lateinit var binding: ActivityMainBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var refreshing = false
    private var checkingUpdate = false
    private var accAsked = false

    /** 本次启动交给了引导页，binding 没初始化，后续生命周期全部跳过 */
    private var redirectedToOnboarding = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 首次打开：先让位给引导页，它讲完「开始使用」再把这里拉起来
        if (!Prefs.onboardDone) {
            redirectedToOnboarding = true
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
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

        binding.btnIme.setOnClickListener { onImeAction() }

        // 从设置页「已配置的账号」进来时给一个返回入口；直接从桌面启动时不需要
        if (isTaskRoot) {
            // 用 GONE 而不是 INVISIBLE：不留空位，标题才能和下面的内容左对齐
            binding.btnBack.visibility = android.view.View.GONE
        } else {
            // XML 里默认是 GONE，这里必须显式亮出来，否则这一路进来没有返回键
            binding.btnBack.visibility = android.view.View.VISIBLE
            binding.btnBack.setOnClickListener { finish() }
        }

        // 语音输入需要录音权限；输入法服务无法自己申请，在这里预授权一次
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        } else {
            maybeAskAccessibility()
        }
        binding.btnAdd.setOnClickListener {
            startActivity(Intent(this, VendorPickerActivity::class.java))
        }
        binding.btnAbout.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        // 仅调试：adb shell am start -n com.aiime.keyboard/.MainActivity --ez mock_update true
        // 直接弹更新窗看说明排版（一个功能点一行 + 数字序号），正式包不生效
        if (BuildConfig.DEBUG && intent.getBooleanExtra("mock_update", false)) {
            intent.removeExtra("mock_update")
            Updater.mockLatest()?.let { UpdatePrompt.show(this, it) }
        }
        // 仅调试：adb shell am start -n com.aiime.keyboard/.MainActivity --ez test_bg_download true
        // 不弹窗直接开始下载，用来验证「切后台 → 下完 → 发通知」这条链路
        if (BuildConfig.DEBUG && intent.getBooleanExtra("test_bg_download", false)) {
            intent.removeExtra("test_bg_download")
            Updater.mockLatest()?.let { Updater.startDownload(this, it) }
        }
        // 首次启动先把词库部署好，避免第一次打字等太久
        RimeEngine.prepareAsync(this) { ok ->
            Diag.d("rime prepare ok=$ok schema=${RimeEngine.currentSchema()}")
            if (BuildConfig.DEBUG) selfTestRime()
        }
    }

    /** 仅 debug：验证各方案能否出字，结果只进 logcat（adb logcat -s AiIme）。 */
    private fun selfTestRime() {
        // 按词库版本记账：同一个词库只跑一次，词库换版就自动补跑，见 Prefs.rimeSelfTestVersion
        if (Prefs.rimeSelfTestVersion >= RimeEngine.assetVersion) return
        if (!RimeEngine.isReady) {
            Diag.e("rime selftest: engine not ready")
            return
        }
        val original = Prefs.rimeSchema
        val cases = listOf(
            Triple("luna_pinyin", "nihao", "你好"),
            Triple("double_pinyin", "nihk", "你好"),
            Triple("double_pinyin_flypy", "nihc", "你好"),
            Triple("double_pinyin_mspy", "nihk", "你好"),
            // 整句 + 同音字排序：语法模型没挂上时「长」会顶掉「唱」（ASSET_VERSION 25 修的就是这个）
            Triple("double_pinyin_mspy", "vkbfujzvjnihleyiubge", "赵本山最近唱了一首歌"),
            // 日常整句抽查（微软双拼码）
            Triple("double_pinyin_mspy", "m;tmzkuhbadmklhv", "明天早上八点开会"),
            Triple("double_pinyin_mspy", "tazotmgzwofaleyigehsbk", "他昨天给我发了一个红包"),
            Triple("double_pinyin_mspy", "nizlgjufmene", "你在干什么呢"),
            Triple("double_pinyin_mspy", "wodekydidklemzyb", "我的快递到了没有"),
            // 品牌词：dsiedi 既是「懂车帝」也是「动车帝」，词库里得有这个词才排得到第一
            Triple("double_pinyin_mspy", "dsiedi", "懂车帝"),
            // 行业词：财务报表（cai=cl / wu / bao=bk / biao=bc），验证行业词表已进库且排到第一
            Triple("double_pinyin_mspy", "clwubkbc", "财务报表"),
            // 两字行业词（权重只给 5e4 的那一档）：光伏、净息差
            Triple("double_pinyin_mspy", "gdfu", "光伏"),
            Triple("double_pinyin_mspy", "j;xiia", "净息差"),
            // 反向守护：同音的日常词不能被行业词顶掉（车床/车窗，车床已压到 3e4）
            Triple("double_pinyin_mspy", "ieid", "车窗"),
            Triple("double_pinyin_abc", "nihk", "你好"),
            Triple("double_pinyin_pyjj", "nihd", "你好"),
            Triple("wubi86", "wqvb", "你好")
        )
        cases.forEach { (schema, keys, expect) ->
            RimeEngine.selectSchema(schema)
            RimeEngine.clearComposition()
            keys.forEach { RimeEngine.input(RimeEngine.keyCodeOf(it)) }
            val preedit = RimeEngine.preedit()
            val cands = RimeEngine.candidates(5).map { if (it.comment.isEmpty()) it.text else "${it.text}(${it.comment})" }
            // 只断言第一候选，不 select/commit：提交会把选中的句子写进用户词库，
            // 自测跑一次就把错误句子学进去，之后再修也压不下去
            val pass = cands.firstOrNull() == expect
            RimeEngine.clearComposition()
            val line = "selftest ${if (pass) "PASS" else "FAIL"} $schema [$keys] preedit=$preedit cands=$cands"
            if (pass) Diag.d(line) else Diag.e(line)
        }
        RimeEngine.selectSchema(original)
        RimeEngine.clearComposition()
        Prefs.rimeSelfTestVersion = RimeEngine.assetVersion
        Diag.d("selftest done, restored schema=$original")
    }

    override fun onResume() {
        super.onResume()
        if (redirectedToOnboarding) return
        renderProviders()
        renderPrefs()
        refreshAccounts()
        loadStatus()
        // 后台下载：接上没下完的任务（App 被杀过也在这里接回来）
        Updater.resumeBackground(this)
        // 通知点进来（EXTRA_INSTALL_READY）就直接续装，不再多问一句
        if (!consumeInstallReady()) UpdatePrompt.resumePendingInstall(this)
        if (!consumeOpenUpdate()) maybeCheckUpdate()
    }

    /** 「新版本已下载」的通知点进来：直接装。 */
    private fun consumeInstallReady(): Boolean {
        if (!intent.getBooleanExtra(EXTRA_INSTALL_READY, false)) return false
        intent.removeExtra(EXTRA_INSTALL_READY)
        Updater.restorePending(this)
        val apk = Updater.pendingApk ?: return false
        if (!Updater.canInstall(this)) return false
        Updater.installApk(this, apk)
        return true
    }

    /**
     * 从键盘顶部更新条进来：直接用键盘查到的结果弹窗，不再请求一次接口。
     * 返回 true 表示已经处理过，本次不再走常规的节流检查。
     */
    private fun consumeOpenUpdate(): Boolean {
        if (!intent.getBooleanExtra(EXTRA_OPEN_UPDATE, false)) return false
        intent.removeExtra(EXTRA_OPEN_UPDATE)
        val info = Updater.cachedLatest ?: return false
        if (!Updater.isNewer(info)) return false
        UpdatePrompt.show(this, info)
        return true
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // 系统权限弹窗关掉之后再问无障碍，别两个弹窗叠在一起
        if (requestCode == REQ_MIC) maybeAskAccessibility()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // region 状态

    private fun loadStatus() {
        scope.launch {
            val imeOn = withContext(Dispatchers.IO) { isImeEnabled() }
            val accOn = withContext(Dispatchers.IO) { ScreenReaderService.isEnabled(this@MainActivity) }
            applyStatus(imeOn, accOn)
        }
    }

    private fun applyStatus(imeOn: Boolean, accOn: Boolean) {
        binding.imeState.text = getString(if (imeOn) R.string.ime_status_on else R.string.ime_status_off)
        binding.btnIme.text = getString(if (imeOn) R.string.ime_action_switch else R.string.ime_action_on)
        binding.btnIme.setOnClickListener { onImeAction() }

        binding.accState.text = getString(if (accOn) R.string.acc_status_on else R.string.acc_status_off)
        binding.btnAcc.text = getString(if (accOn) R.string.acc_action_manage else R.string.acc_action_on)
        binding.btnAcc.setOnClickListener { showAccessibilityGuide() }
    }

    private fun isImeEnabled(): Boolean {
        val imm = getSystemService(InputMethodManager::class.java) ?: return false
        return imm.enabledInputMethodList.any { it.packageName == packageName }
    }

    private fun onImeAction() {
        val imm = getSystemService(InputMethodManager::class.java)
        if (isImeEnabled()) {
            runCatching { imm?.showInputMethodPicker() }
        } else {
            runCatching { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        }
    }

    private fun showAccessibilityGuide() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.acc_guide_title)
            .setMessage(R.string.acc_guide_body)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.acc_guide_go) { _, _ -> openAccessibilitySettings() }
            .show()
    }

    /**
     * 首次打开时主动问一次无障碍授权。同意就直接跳到轻语这一条的开关页，
     * 不再让用户自己去设置里一层层找（系统不允许应用直接改这个开关）。
     * 拒绝后不再弹，状态卡的「未授权 / 去授权」照旧保留。
     */
    private fun maybeAskAccessibility() {
        if (accAsked) return
        accAsked = true
        if (Prefs.accPromptAnswered) return
        if (ScreenReaderService.isEnabled(this)) {
            Prefs.accPromptAnswered = true
            return
        }
        Prefs.accPromptAnswered = true
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.acc_first_title)
            .setMessage(R.string.acc_first_body)
            .setNegativeButton(R.string.acc_first_later, null)
            .setPositiveButton(R.string.acc_first_allow) { _, _ -> openAccessibilitySettings() }
            .show()
    }

    /** 直接跳到本服务的无障碍详情页，不成功再退到列表 / 系统设置。 */
    private fun openAccessibilitySettings() {
        if (!ScreenReaderService.openSettings(this)) {
            android.widget.Toast.makeText(this, R.string.acc_guide_title, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // endregion

    // region 版本更新

    /** 回前台时静默检查：发现新版本才弹窗；12 小时节流见 [Updater.AUTO_CHECK_INTERVAL_MS]。 */
    private fun maybeCheckUpdate() {
        if (checkingUpdate) return
        if (Updater.manifestUrl().isEmpty()) return
        if (System.currentTimeMillis() - Prefs.updateLastCheck < Updater.AUTO_CHECK_INTERVAL_MS) return
        Prefs.updateLastCheck = System.currentTimeMillis()
        checkingUpdate = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { Updater.checkForUpdate() }
                    .onFailure { Diag.d("update check failed: ${it.message}") }
            }
            checkingUpdate = false
            val info = result.getOrNull() ?: return@launch
            Updater.cachedLatest = info
            if (info.displayName == Prefs.updateSkippedVersion) return@launch
            if (isFinishing || isDestroyed) return@launch
            UpdatePrompt.show(this@MainActivity, info)
        }
    }

    // endregion

    // region 账号卡片

    private fun renderProviders() {
        val container = binding.providerList
        container.removeAllViews()
        val providers = Prefs.providers()
        if (providers.isEmpty()) {
            container.addView(TextView(this).apply {
                setText(R.string.account_empty)
                textSize = 12f
                setTextColor(color(R.color.muted))
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(dp(2), dp(4), dp(2), dp(8))
            })
            return
        }
        providers.forEach { container.addView(providerCard(it)) }
    }

    private fun providerCard(provider: Provider): View {
        val isActive = provider.id == Prefs.activeId()
        val cached = AccountCache.get(provider.id)
        val calls = UsageStats.calls(provider.id)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_click)
            setPadding(dp(16), dp(13), dp(16), dp(13))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            isClickable = true
            setOnClickListener { openEditor(provider.id) }
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = provider.name
            textSize = 15f
            setTextColor(color(R.color.on_surface))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        titleRow.addView(TextView(this).apply {
            text = provider.type.label
            textSize = 10f
            setTextColor(color(R.color.accent))
            setBackgroundResource(R.drawable.bg_tag)
            setPadding(dp(6), dp(3), dp(6), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        })
        if (provider.builtin) {
            titleRow.addView(TextView(this).apply {
                text = getString(R.string.builtin_tag)
                textSize = 10f
                setTextColor(color(R.color.success))
                setBackgroundResource(R.drawable.bg_tag)
                setPadding(dp(6), dp(3), dp(6), dp(3))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(6) }
            })
        }
        titleRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        // 两种状态共用同一套内边距和字号：药丸背景只是多一层 drawable，
        // 不再额外加 padding，否则行高会被撑大，「当前使用」和「设为当前」就会一高一低。
        titleRow.addView(TextView(this).apply {
            text = getString(if (isActive) R.string.account_active else R.string.account_use)
            textSize = 11f
            setTextColor(color(if (isActive) R.color.success else R.color.accent))
            setPadding(dp(10), dp(5), dp(10), dp(5))
            if (!isActive) {
                // 只有可点的那一侧加药丸底，文字位置靠 padding 对齐
                setBackgroundResource(R.drawable.bg_pill_soft)
                setOnClickListener {
                    Prefs.setActiveId(provider.id)
                    AccountCache.invalidate(provider.id)
                    renderProviders()
                    refreshAccounts()
                }
            }
        })
        card.addView(titleRow)

        card.addView(TextView(this).apply {
            text = statusLine(provider, cached, calls)
            textSize = 12f
            setTextColor(color(R.color.muted))
            setPadding(0, dp(7), 0, 0)
            maxLines = 2
        })

        return card
    }

    private fun statusLine(provider: Provider, cached: AccountInfo?, calls: Int): String {
        if (provider.baseUrl.isBlank()) return "无公开接口，改用其他服务商"
        if (provider.apiKey.isBlank() && !provider.type.keyOptional) {
            return if (provider.builtin && provider.type == ProviderType.BUILTIN) {
                getString(R.string.account_builtin_empty)
            } else {
                getString(R.string.account_key_missing)
            }
        }
        val parts = ArrayList<String>()
        cached?.userName?.let { parts.add("@$it") }
        cached?.balanceText?.let { parts.add("$it") }
        cached?.note?.let { parts.add(it) }
        parts.add(getString(R.string.account_calls_value, calls))
        if (parts.size == 1) parts.add(0, provider.model)
        return parts.joinToString(" · ")
    }

    private fun refreshAccounts() {
        if (refreshing) return
        val targets = Prefs.providers().filter { it.ready && AccountCache.get(it.id) == null }
        if (targets.isEmpty()) return
        refreshing = true
        scope.launch {
            var changed = false
            targets.forEach { provider ->
                val info = withContext(Dispatchers.IO) {
                    runCatching { AiClient.fetchAccount(provider) }.getOrNull()
                }
                if (info != null) {
                    AccountCache.put(provider.id, info)
                    changed = true
                }
            }
            refreshing = false
            if (changed) renderProviders()
        }
    }

    // endregion

    // region 偏好

    private fun renderPrefs() {
        val container = binding.prefCard
        container.removeAllViews()

        container.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_auto),
                getString(R.string.pref_auto_sub),
                Prefs.autoSuggest
            ) { Prefs.autoSuggest = it }
        )
        container.addView(FormUi.divider(this))
        container.addView(
            FormUi.switchRow(
                this,
                getString(R.string.pref_capture),
                getString(R.string.pref_capture_sub),
                Prefs.captureEnabled
            ) {
                Prefs.captureEnabled = it
                if (!it) ScreenContextStore.clear()
            }
        )
        container.addView(FormUi.divider(this))
        container.addView(
            FormUi.optionRow(
                this,
                getString(R.string.pref_count),
                Prefs.COUNTS.map { getString(R.string.count_option, it) },
                Prefs.COUNTS.indexOf(Prefs.suggestCount)
            ) { index ->
                Prefs.suggestCount = Prefs.COUNTS[index]
                renderPrefs()
            }
        )
        container.addView(FormUi.divider(this))
        container.addView(
            FormUi.optionRow(
                this,
                getString(R.string.pref_tone),
                Prefs.TONES,
                Prefs.TONES.indexOf(Prefs.tone)
            ) { index ->
                Prefs.tone = Prefs.TONES[index]
                renderPrefs()
            }
        )
    }

    // endregion

    private fun openEditor(providerId: String?) {
        startActivity(
            Intent(this, ProviderEditActivity::class.java).apply {
                providerId?.let { putExtra(ProviderEditActivity.EXTRA_ID, it) }
            }
        )
    }

    private fun color(res: Int) = ContextCompat.getColor(this, res)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
