package com.aiime.keyboard.ime

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.aiime.keyboard.R
import com.aiime.keyboard.BuildConfig
import com.aiime.keyboard.Diag
import com.aiime.keyboard.EXTRA_OPEN_UPDATE
import com.aiime.keyboard.EXTRA_SETTINGS_SCROLL_TO
import com.aiime.keyboard.ImagePickActivity
import com.aiime.keyboard.MainActivity
import com.aiime.keyboard.Perf
import com.aiime.keyboard.SETTINGS_ANCHOR_AI
import com.aiime.keyboard.SETTINGS_ANCHOR_CONTEXT
import com.aiime.keyboard.SETTINGS_ANCHOR_HW
import com.aiime.keyboard.SETTINGS_ANCHOR_MODEL
import com.aiime.keyboard.SETTINGS_ANCHOR_VOICE
import com.aiime.keyboard.SettingsActivity
import com.aiime.keyboard.ai.AccountCache
import com.aiime.keyboard.ai.AiClient
import com.aiime.keyboard.ai.AiException
import com.aiime.keyboard.ai.AiImage
import com.aiime.keyboard.ai.AiMemory
import com.aiime.keyboard.ai.AiTurn
import com.aiime.keyboard.ai.PredictEngine
import com.aiime.keyboard.ai.ReplyEngine
import com.aiime.keyboard.ai.ZhipuVisionOcr
import com.aiime.keyboard.context.ScreenContext
import com.aiime.keyboard.context.ScreenContextStore
import com.aiime.keyboard.context.ScreenReaderService
import com.aiime.keyboard.data.CandidateMemory
import com.aiime.keyboard.data.ClipHistory
import com.aiime.keyboard.data.ClipItem
import com.aiime.keyboard.data.Phrase
import com.aiime.keyboard.data.PhraseStore
import com.aiime.keyboard.data.Provider
import com.aiime.keyboard.data.ProviderType
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.Updater
import com.aiime.keyboard.data.EmojiSearch
import com.aiime.keyboard.databinding.ViewKeyboardBinding
import com.aiime.keyboard.theme.GlassStyle
import com.aiime.keyboard.theme.SkinDrawables
import com.aiime.keyboard.ui.ChipKind
import com.aiime.keyboard.ui.ChipPool
import com.aiime.keyboard.ui.ChipSpec
import com.aiime.keyboard.theme.SkinManager
import com.aiime.keyboard.theme.SkinPalette
import com.aiime.keyboard.rime.PinyinGuess
import com.aiime.keyboard.rime.RimeEngine
import com.aiime.keyboard.ui.CjkFont
import com.aiime.keyboard.ui.LangKeyView
import com.aiime.keyboard.ui.SwapHost
import com.aiime.keyboard.ui.KeyFeedback
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「问一下 AI」的系统提示。多轮提醒必须写在这里：
 * 历史消息只是「上文」，不明确要求模型用它，追问照样会被当成全新问题答。
 */
internal const val ASK_SYSTEM =
    "你是中文助手，回答简洁明确，不要客套话。" +
        "这是多轮对话：结合上文理解省略和指代（如「他」「那个」「这首歌」），" +
        "上文没有的信息不要编造；与上文无关的新问题正常回答即可。"

class AiImeService : InputMethodService() {

    companion object {
        @Volatile
        var instance: AiImeService? = null

        @Volatile
        var isVisible: Boolean = false
            private set

        /** 输入法里开着面板（工具/上下文/账号/问 AI）：截图 OCR 要避开，别把面板的字当成聊天内容 */
        @Volatile
        var overlayOpen: Boolean = false
            private set

        fun markOverlay(open: Boolean) {
            overlayOpen = open
        }

        /**
         * 安全输入模式：当前输入框是密码/验证码/账号类，或所在应用是银行/支付等敏感应用。
         * 此时暂停 AI 读屏、自动建议、剪贴板历史，避免把敏感信息交给模型或留在内存。
         */
        @Volatile
        var secureInput: Boolean = false
            private set

        /**
         * 判断当前输入框是否需要进入安全输入模式：密码类输入框，或敏感应用内的输入框。
         * 判定逻辑在 [SecureInput]（纯函数，单测覆盖 inputType 矩阵），这里只做一次委托。
         */
        fun isSecureField(info: android.view.inputmethod.EditorInfo?): Boolean =
            info != null && SecureInput.isSecure(info.inputType, info.packageName?.toString())

        /** 状态栏模型行每帧停留时长：短于 3 秒读者跟不上，长于 5 秒轮一圈要等太久 */
        private const val MODEL_FRAME_MS = 3500L

        /** 连点 ⇧ 判锁定的窗口：再长会把「按错了又按一次」也当成锁定 */
        private const val SHIFT_DOUBLE_TAP_MS = 320L

        /** 符号页数量（不含表情页）：翻页键上直接显示 x/5 */
    }

    private var binding: ViewKeyboardBinding? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())


    /**
     * 状态栏第二行的轮播帧号。三个功能各用各的模型（AI / 语音 / 手写），
     * 一行装不下，就按 [MODEL_FRAME_MS] 逐帧轮。
     */

    private val modelTick = object : Runnable {
        override fun run() {
            if (!isVisible) return
            rail.frame++
            updateAccountBar()
            handler.postDelayed(this, MODEL_FRAME_MS)
        }
    }

    /** 键盘内更新检查：12 小时最多发一次请求，与主界面共用同一条时间戳 */
    private var updateChecking = false

    private var page: Page = Page.LETTERS
    /**
     * 符号页当前分类。默认落在「中文」而不是「最近」：
     * 第一次打开时最近还是空的，空屏比标点更让人不知道该点哪。
     * 之后沿用上次停留的分类。
     */
    private var symbolGroup: SymbolGroup = SymbolGroup.fromId(Prefs.symbolGroup)
    private var emojiSearching = false
    private var emojiQuery = ""
    private var layout: String = Prefs.LAYOUT_QWERTY
    private var shift = false
    /** 大写锁定：连点两下 ⇧ 或长按 ⇧ 进入，再点一下退出。 */
    private var shiftLock = false
    /** 上一次点 ⇧ 的时刻，用来判断是不是连点（见 [onShiftKey]）。 */
    private var lastShiftTapAt = 0L
    private var chinese = true
    private var keyboardVisible = false

    /** 上次构建键盘时的明暗状态，用于判断系统切换深浅色后是否需要重绘 */
    private var lastDark = SkinManager.isDark()

    /** 上次构建键盘时用的皮肤签名；皮肤/模式变了就整块重建，避免残留旧配色 */
    private var builtSkin = ""

    /** 上屏后的联想候选（由 PredictEngine 提供），与拼音候选是两套东西 */
    private var predictList: List<String> = emptyList()

    /** 上屏学习：记住上一个可学的词，判断这次要不要写一条联想 */
    private val learner = CommitLearner()

    /** 左下角是否正显示分号（组合态）；只换这个键的文字，不再重建整块键盘 */
    private var semiSlotActive = false

    /** Rime 部署期间攒下的按键，就绪后一次性补喂，避免拼音被当英文上屏 */
    private val pendingKeys = StringBuilder()

    /**
     * 部署期最多攒几个键。全拼单字最长 6（zhuang），双拼/五笔更短，8 够用。
     * 原来无限攒：部署慢时用户连按几十下，就绪后一次性喂进引擎，
     * 拼出一串没有候选的废码，后面再怎么按都被这串东西吞掉，表现就是「按键打不了字」。
     */
    private val MAX_PENDING_KEYS = 8

    /** 组合态里超过这个长度还没候选，就当废码丢掉；正常编码 <= 6，留一倍余量 */
    private val MAX_STALE_PREEDIT = 12

    /** AI 边打边补全的系统提示：只要「接着写」的那半句，别的都不要 */
    private val SMART_SYSTEM = """
        你是中文输入法的续写引擎。用户正在一个输入框里打字，请你接着「已有内容」往下写半句到一句。
        要求：
        1. 只输出续写出来的文字，不要重复已有内容，不要解释，不要加引号或标点前缀；
        2. 不超过 20 个汉字，宁可短一点；
        3. 语气与已有内容一致；已有内容是英文时不要续写。
    """.trimIndent()

    private fun flushPendingKeys() {
        if (pendingKeys.isEmpty()) return
        if (!RimeEngine.isReady) return
        val buffered = if (pendingKeys.length > MAX_PENDING_KEYS) {
            pendingKeys.takeLast(MAX_PENDING_KEYS)
        } else {
            pendingKeys.toString()
        }
        pendingKeys.setLength(0)
        buffered.forEach { onText(it.toString()) }
    }

    /** 本轮附图（base64 data URL）与两个面板间的归属，状态在 AskImageHolder 里 */
    private val askImage: AskImageHolder by lazy { AskImageHolder(askImageHost) }
    private var askMode = false

    /**
     * 光标当前是否真在面板输入框里。
     *
     * 上屏/删除/清空一律跟着它走：面板开着不等于光标在面板里，
     * 用户可能已经点回宿主 App 的输入框。之前用 [askMode] 当判据，
     * 结果面板开着时语音、退格全打在宿主的输入框上。
     */
    private var askCursor = false

    /** 光标落在面板输入框里才算；宿主输入框重新接管后自动为 false */
    private fun editingInPanel(): Boolean = askMode && askCursor

    /**
     * 刚把光标交给面板的时刻。宿主的 selection 回调常常只是弹键盘的副作用，
     * 在这个窗口内收到先当成噪声，别把目标抢回去。
     */
    private var askCursorGuardAt = 0L

    /**
     * 宿主编辑框的选区变了 —— 用户点回了宿主输入框，光标不在面板里了。
     *
     * 面板自己是独立窗口，宿主那边的点击不会发给我们任何触摸事件，
     * 只有这个回调能把「光标已经走了」这个事实告诉输入法。
     */
    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(
            oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd
        )
        val same = oldSelStart == newSelStart && oldSelEnd == newSelEnd
        if (askMode && askCursor && !same &&
            System.currentTimeMillis() - askCursorGuardAt > 400
        ) {
            askCursor = false
            Diag.d("askCursor -> host: sel $oldSelStart/$oldSelEnd -> $newSelStart/$newSelEnd")
        }
    }

    /** 最近一次上屏内容与时间，用于撤销 */
    private var undoText: String? = null
    private var undoAt = 0L

    /** 引导气泡等布局宽度的重试次数，见 showToolsHintOnce */
    private var toolsHintTries = 0


    /**
     * 键盘行高，集中在这里调，改大小只动这两处。
     * 设置里的「键盘高度」是百分比（80~120），乘在 42dp 的基准上——
     * 手小/单手时调低一档能少伸一截拇指，这是输入法最常被抱怨的地方。
     */
    private val keyRowHeightDp: Int
        get() = (42 * Prefs.keyboardHeightPct / 100f).toInt()

    /** 上次渲染用的高度百分比；设置改了要在下次弹键盘时整块重建 */
    private var builtHeightPct = 100

    /**
     * 底行下面给系统手势横线（导航栏）让出的高度。
     * 魅族 20 Pro 手势导航的导航栏 inset 实测 85px = 25dp，跟这里一致：
     * 让出这一条后横线落在键外，又不至于像整条装饰带那样空一大截。
     */
    private val bottomNavDp = 25f

    /**
     * 字符键（字母 / 数字 / 标点 / 表情）统一字号。
     *
     * 42dp 的键高原本配 21sp，字母几乎把键面撑满，行与行挤成一片黑；
     * 收到 18sp 后上下各留出 3dp 呼吸位，整块键面的观感清爽很多，
     * 单手盲打时字母轮廓依然清晰。数字页、符号页一起跟着走，翻页时字重才不会忽大忽小。
     */

    /** 按下时键位缩到多小：足够明显，又不至于让键面上的字跟着糊掉 */
    private val PRESS_SCALE = 0.94f

    /** 当前皮肤取色表：每次都按「皮肤 + 明暗模式」实时解析，换肤后立即生效。 */
    private val pal get() = SkinManager.palette()

    /** 设置页里改完皮肤或明暗模式后，键盘当场重绘；没显示时不折腾。 */
    private val skinListener: () -> Unit = {
        if (isVisible) handler.post {
            transparentImeWindow()
            runCatching { setInputView(onCreateInputView()) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Diag.init(filesDir)
        Diag.d("svc onCreate")
        // Flyme 会把第三方 App 的 logcat 整段吞掉，崩溃现场只能落盘再 run-as 拉。
        // 只在 debug 包生效，release 不写文件。
        if (BuildConfig.DEBUG) {
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                runCatching {
                    File(filesDir, "crash.txt").writeText(
                        "thread=${thread.name}\n" + android.util.Log.getStackTraceString(error)
                    )
                }
                prev?.uncaughtException(thread, error)
            }
        }
        transparentImeWindow()
        SkinManager.addListener(skinListener)
        // 按键音采样先解码好：服务一起就把 SoundPool 预热掉，
        // 别等第一次按键才 load——那一次会因为解码没完成而没声音
        KeyFeedback.warmUp(this)
        // 联想索引 2MB，读 assets 放到后台，避免阻塞输入法服务启动
        scope.launch(Dispatchers.IO) { PredictEngine.load(this@AiImeService) }
    }

    /**
     * 输入法窗口的底色必须是透明的，否则玻璃皮肤里画多透的底板都叠在一层白纸上。
     * 只在 onCreate 里设一次不够：部分 ROM（Flyme）在键盘每次重新挂到新界面、
     * 或者窗口被重建时会重新按主题铺一遍 windowBackground，
     * 于是「透明」皮肤时透时不透——每次弹出、每次换肤都再压一次。
     */
    private fun transparentImeWindow() {
        val w = runCatching { window?.window }.getOrNull()
        val decorColor = ((w?.decorView?.background) as? android.graphics.drawable.ColorDrawable)?.color
        Diag.d("transparentImeWindow w=${w != null} fmt=${w?.attributes?.format} decorColor=${decorColor?.let { Integer.toHexString(it) }}")
        runCatching {
            w?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                // 光设 window 的背景还不够：decor 自己那层白底会把半透明的键盘重新垫白
                decorView?.setBackgroundColor(Color.TRANSPARENT)
                setDimAmount(0f)
                // 屏幕最下面那条 68dp 的黑灰带不是我们画的，是系统给「透明导航栏」自动铺的
                // 对比度底衬（LayoutParams.NAVIGATION_BAR_CONTRAST_ENFORCED）。
                // 输入法窗口是 TRANSPARENT + edge-to-edge，系统判定底栏「没底色」就压一层近黑
                // 毛玻璃上去，正好把空格行糊掉；魅蓝/魅族上这层是 ScreenDecorOverlayBottom
                // 窗口(pfl 带 IS_ROUNDED_CORNERS_OVERLAY)在画，压在我们窗口上面，所以点得到按键。
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    isNavigationBarContrastEnforced = false
                    isStatusBarContrastEnforced = false
                }
            }
            // 底衬关掉后，手势条前景色得跟着键盘深浅走，否则白底上一条白杠看不见
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                w?.insetsController?.setSystemBarsAppearance(if (SkinManager.isDark()) 0 else mask, mask)
            }
        }.onFailure { Diag.e("transparentImeWindow failed", it) }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        transparentImeWindow()
    }

    override fun onCreateInputView(): View {
        Diag.d("onCreateInputView enter")
        val b = runCatching { ViewKeyboardBinding.inflate(layoutInflater) }
            .onFailure { Diag.e("inflate keyboard failed", it) }
            .getOrElse { return fallbackInputView() }
        binding = b
        // 服务被系统提前拉起过、采样可能还没解码完，这里再兜一次（幂等）
        KeyFeedback.warmUp(this)
        lastDark = SkinManager.isDark()
        builtSkin = skinSignature()
        applyChromeSkin(b)
        applyBottomNavGap(b)
        chinese = Prefs.chineseMode
        b.btnRegenerate.setOnClickListener { generate(manual = true) }
        b.ctxText.setOnClickListener { openContextOrAccessibility() }
        b.accText.setOnClickListener { showAccountPanel() }
        // 长按模型名直接进设置，给熟手一条捷径
        b.accText.setOnLongClickListener { openSettings(); true }
        b.btnSettings.setOnClickListener { openSettings() }
        b.btnTools.setOnClickListener {
            hideToolsHint(b)
            showEditTools()
        }
        ClipHistory.attach(this)
        b.panelClose.setOnClickListener { closePanel() }
        // 长内容面板（剪贴板列表 / AI 回答）按实际可用高度撑开内容，底部提示才贴得住。
        // 短面板（工具）走 fitContent，高度跟着内容走，不参与这套撑高逻辑。
        b.panelScroll.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            if (panel.fitsContent) return@addOnLayoutChangeListener
            val target = v.height - v.paddingTop - v.paddingBottom
            if (target > 0 && b.panelContent.minimumHeight != target) {
                b.panelContent.minimumHeight = target
            }
        }
        b.btnKeyboard.setOnClickListener { toggleKeyboard() }
        b.btnHide.setOnClickListener { requestHideSelf(0) }
        b.btnVoice.setOnClickListener { voice.toggle() }
        hw.bindEntry(b.btnHandwriting)
        voice.setupHoldGesture(b.btnVoice)
        b.btnClip.setOnClickListener { showClipPanel() }
        b.root.post { updateContextBar(); updateAccountBar() }
        b.toolsHint.setOnClickListener { hideToolsHint(b) }
        // 顶部更新条：默认隐藏，只有真检测到新版本才出现
        b.updateBar.setOnClickListener { openUpdatePage() }
        b.btnUpdateGo.setOnClickListener { openUpdatePage() }
        b.root.post { maybeCheckUpdate(b) }
        // 气泡要等 btnTools 量完宽高才摆得准，所以放到下一帧
        b.root.post { showToolsHintOnce(b) }
        setupCandidateBar(b)
        hw.setup(b.kbColumn, b.keyboardPane)
        setupAskPanel(b)
        renderKeyboard()
        updateMode()
        showPlaceholder(rail.placeholderHint(), rail.hintAction())
        RimeEngine.prepareAsync(this) { ok ->
            Diag.d("rime prepare done ok=$ok")
            if (ok) flushPendingKeys()
            refreshCandidates()
        }
        Diag.d("onCreateInputView done")
        return b.root
    }

    /**
     * 底行下方留出导航栏那一条空白，让系统手势横线落在键外。
     * 只算一次、直接写进 padding：挂 OnApplyWindowInsetsListener 在首次 traversal 里改
     * padding 会再触发一次 requestLayout，魅族上输入法窗口会卡在 NO_SURFACE 弹不出来。
     */
    private fun applyBottomNavGap(b: ViewKeyboardBinding) {
        val gap = (bottomNavDp * resources.displayMetrics.density).toInt()
        val pane = b.keyboardPane
        if (pane.paddingBottom == gap) return
        // View 只有 getPaddingBottom()，没有 setPaddingBottom，改底部要整组重设
        pane.setPadding(pane.paddingLeft, pane.paddingTop, pane.paddingRight, gap)
    }

    /**
     * 布局 XML 里写死的颜色，在这里统一换成当前皮肤。
     * 动态创建的视图（按键、回复卡片、各面板）直接按 pal 现画，不走这一层。
     */
    private fun applyChromeSkin(b: ViewKeyboardBinding) {
        Diag.d("chrome skin=${Prefs.skinId} glass=${pal.glass} surfA=${(Color.alpha(pal.surface))} keyA=${Color.alpha(pal.keyBg)}")
        b.root.background = SkinDrawables.keyboardBg(pal)
        // 玻璃皮肤下面板留一点透明度，透出底板的流光；其它皮肤就是原来的纯色
        b.panel.background = SkinDrawables.panelBg(pal)

        b.ctxDot.background = SkinDrawables.dot(pal)
        b.ctxText.setTextColor(pal.muted)
        b.accText.setTextColor(pal.accent)
        b.btnClip.setTextColor(pal.muted)
        b.btnHandwriting.setTextColor(pal.muted)
        b.btnTools.setTextColor(pal.muted)
        b.toolsHintText.setTextColor(pal.accent)
        b.toolsHintText.background = SkinDrawables.hintBubble(pal)
        b.toolsHintCaret.setColorFilter(pal.accentSoft)
        // 模式切换是次要动作，跟手写/工具同色，不让 accent 抢焦点；无背景
        b.btnKeyboard.setTextColor(pal.muted)
        syncModeButton(b)
        b.btnVoice.setTextColor(pal.muted)
        b.btnSettings.setTextColor(pal.muted)
        b.btnHide.setColorFilter(pal.muted)

        b.panelTitle.setTextColor(pal.accent)
        b.panelClose.setTextColor(pal.muted)

        // 顶部的 1dp 分隔线（布局里 kbColumn 的第一个子 View）
        // 玻璃皮肤的白描边压在浅色底上看不见，换成一层极淡的字色
        b.kbColumn.getChildAt(0)?.setBackgroundColor(
            if (pal.glass != GlassStyle.NONE) ColorUtils.setAlphaComponent(pal.onSurface, 0x14) else pal.stroke
        )

        // 「回复建议」小标题 + 右侧「换一批」
        (b.suggestHeader.getChildAt(0) as? TextView)?.setTextColor(pal.muted)
        b.btnRegenerate.setTextColor(pal.accent)
        b.progress.indeterminateTintList = ColorStateList.valueOf(pal.accent)
    }

    /** 万一布局炸了，至少给一个能用的兜底键盘，而不是整块空白。 */    private fun fallbackInputView(): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.surface)
            addView(TextView(this@AiImeService).apply {
                text = "键盘加载失败，请重装应用"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(pal.muted)
                setPadding(dp(16), dp(24), dp(16), dp(24))
            })
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(160)
            )
        }
    }

    /** 皮肤 + 明暗模式的组合签名，用来判断缓存的键盘视图还能不能直接用。 */
    private fun skinSignature(): String =
        "${SkinManager.skin().id}/${SkinManager.mode()}/${if (SkinManager.isDark()) "dark" else "light"}"

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        isVisible = true
        transparentImeWindow()
        Diag.d("onStartInputView viewShown=${isInputViewShown}")
        // 安全输入模式：密码/账号类输入框或银行支付应用，暂停 AI 读屏、自动建议与剪贴板历史
        secureInput = isSecureField(info)
        ClipHistory.paused = secureInput
        if (secureInput) {
            ScreenContextStore.clear()
            ScreenContextStore.keyboardTopY = 0
            ScreenContextStore.draftHint = ""
        }
        // 输入视图被重建过（换皮肤/换 App）时面板可能已经不在屏幕上，
        // 这时不能还认为文字要往面板里送，否则字会打进看不见的输入框。
        // 面板还在屏上的情况不动光标判定：交给 onUpdateSelection 判断宿主是否接管。
        if (askMode && !ask.isOnScreen) {
            askMode = false
            askCursor = false
        }
        // 皮肤或明暗模式在上次弹出之后变过：整块重建，别让旧配色残留
        if (binding != null && builtSkin != skinSignature()) {
            runCatching { setInputView(onCreateInputView()) }
        }
        // 默认进字母键盘：打开输入框第一诉求是打字，AI 建议按需切换
        keyboardVisible = true
        chinese = Prefs.chineseMode
        // 新的输入会话不继承上次的联想
        predictList = emptyList()
        learner.reset()
        layout = Prefs.keyboardLayout
        applyLayoutSchema()
        RimeEngine.prepareAsync(this) { ok -> if (ok) flushPendingKeys(); refreshCandidates() }
        ScreenContextStore.listener = { ctx -> onContextChanged(ctx) }
        ScreenContextStore.statusListener = {
            updateContextBar()
            // 建议模式下占位文案也是「读屏状态」的一部分，扫描结果变了要跟着换
            if (!keyboardVisible && !cards.generating) {
                showPlaceholder(rail.placeholderHint(), rail.hintAction())
            }
        }
        semiSlotActive = false
        renderKeyboard()
        updateMode()
        updateContextBar()
        // 键盘刚弹出时无障碍事件多半已经发完了（切聊天页、点输入框都在键盘可见之前），
        // 不主动扫就只能等用户下一次打字，状态栏会一直挂着提示语。这里补两次：
        // 一次抢速度，一次等窗口/列表稳下来。
        if (!secureInput) {
            ScreenReaderService.requestScan(180)
            ScreenReaderService.requestScan(650)
        }
        // 新会话进来时面板必定是关着的；截图 OCR 靠这个标记避开面板自己的字
        markOverlay(false)
        // 截图 OCR 只认「键盘顶端以上」的区域，窗口量出位置后再把这根线告诉读屏服务
        binding?.root?.post {
            val loc = IntArray(2)
            if (runCatching { binding?.root?.getLocationOnScreen(loc) }.isSuccess && loc[1] > 0) {
                ScreenContextStore.keyboardTopY = loc[1]
                Diag.d("keyboardTopY=${loc[1]}")
            }
            // 截图 OCR 会把输入框里已有的字一起认出来，那是「我要发的内容」不是聊天上下文
            ScreenContextStore.draftHint =
                runCatching { currentInputConnection?.getTextBeforeCursor(600, 0)?.toString() }
                    .getOrNull().orEmpty()
        }
        // 每次新会话从「AI 模型」这一帧起轮，用户先看到最常用的那个
        rail.frame = 0
        updateAccountBar()
        handler.removeCallbacks(modelTick)
        handler.postDelayed(modelTick, MODEL_FRAME_MS)
        binding?.let { maybeCheckUpdate(it) }
        refreshAccountQuietly()
        notifyAccessEnabled()
        // 从相册选图回来时输入视图可能被重建，等它稳下来把提问面板恢复回去
        if (askImage.hasRestorePending()) {
            handler.postDelayed({
                if (!isVisible) return@postDelayed
                askImage.takeRestoreDraft()?.let { openAskPanel(it) }
            }, 150)
        }
        // 首次使用先问一次无障碍授权，问完这轮不自动生成（面板挡着，生成了也看不见）
        if (maybePromptAccessFirstRun()) return
        if (Prefs.autoSuggest && !access.promptPending && !secureInput) {
            handler.postDelayed({ generate(manual = false) }, 700)
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        isVisible = false
        secureInput = false
        ClipHistory.paused = false
        markOverlay(false)
        ScreenContextStore.keyboardTopY = 0
        ScreenContextStore.draftHint = ""
        // 离开输入框（例如退出聊天页）后联想必须失效，
        // 否则下次进来会看到上一条消息末尾词的下文联想
        predictList = emptyList()
        learner.reset()
        ScreenContextStore.listener = null
        ScreenContextStore.statusListener = null
        handler.removeCallbacksAndMessages(null)
        pendingKeys.setLength(0)
        RimeEngine.clearComposition()
        // 收起键盘时候选栏要让位：把状态区放回来，下次进来是干净的空闲态
        applyBarSwap(false)
        // 这里不再 refreshCandidates：收键盘时去读候选，
        // Rime 正处于清空过渡态，数组可能是 null（曾因此崩过进程）。
        // 下次 onStartInputView 会重新刷新。
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        voice.destroy()
        runCatching { deletePulse?.cancel() }
        deletePulse = null
        scope.cancel()
        handler.removeCallbacksAndMessages(null)
        isVisible = false
        ScreenContextStore.listener = null
        ScreenContextStore.statusListener = null
        SkinManager.removeListener(skinListener)
        super.onDestroy()
    }

    /**
     * 「跟随系统」模式下系统切了深浅色，键盘要立刻跟上；
     * 显式选了白天/夜间时不动，用户的选择优先。
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Application 的回调偶尔会晚于输入法，这里再主动对一次系统深浅色
        SkinManager.refreshSystem()
        val changed = SkinManager.isDark() != lastDark
        if (changed && SkinManager.mode() == SkinManager.MODE_AUTO && isVisible && binding != null) {
            handler.post { runCatching { setInputView(onCreateInputView()) } }
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    /**
     * 默认实现会看设备配置：只要系统认为接了硬件键盘（config.keyboard != NOKEYS），
     * 就返回 false，于是 IMMS 认为"不需要软键盘"，点输入框什么都不会弹。
     * 魅族等机型常上报一个幽灵 QWERTY 设备，表现就是第三方输入法完全不出现。
     * 我们是功能键盘（AI 建议、语音、候选栏），必须始终显示。
     */
    override fun onEvaluateInputViewShown(): Boolean = true

    // region 语音输入（录音、分段识别、纠错与标点整理都在 VoiceController）

    private val voice: VoiceController by lazy { VoiceController(voiceHost) }

    private val voiceHost: VoiceController.Host = object : VoiceController.Host {
        override fun context() = this@AiImeService
        override val scope: CoroutineScope get() = this@AiImeService.scope
        override fun toast(text: String) = this@AiImeService.toast(text)
        override fun string(id: Int, vararg args: Any) =
            if (args.isEmpty()) getString(id) else getString(id, *args)
        override fun openSettings(scrollTo: String) =
            this@AiImeService.openSettings(scrollTo = scrollTo)
        override fun keyboardVisible() = this@AiImeService.keyboardVisible
        override fun showStatusLine(text: String) {
            // 键盘收起、候选栏还没建的时候不要动视图层
            if (this@AiImeService.keyboardVisible) bar.showStatusLine(text)
        }
        override fun refreshCandidates() = this@AiImeService.refreshCandidates()
        override fun commit(text: String) = this@AiImeService.commit(text)
        override fun sendEnter() = this@AiImeService.sendEnter()
        override fun clearAllText() = this@AiImeService.clearAllText()
        override fun undoLastCommit() = this@AiImeService.undoLastCommit()
        override fun editingInPanel() = this@AiImeService.editingInPanel()
        override fun insertIntoAskInput(text: String) =
            this@AiImeService.insertIntoAskInput(text)
        override fun askText() = ask.input?.text?.toString()
        override fun askCursor() = ask.input?.selectionEnd ?: 0
        override fun replaceInAskInput(len: Int, text: String) =
            this@AiImeService.replaceInAskInput(len, text)
        override fun renderAskPanel() = this@AiImeService.renderAskPanel()
        override fun inputConnection() = currentInputConnection
        override fun voiceIcon() = binding?.btnVoice
        override fun accentColor() = pal.accent
        override fun mutedColor() = pal.muted
    }

    /**
     * 面板输入框里的局部替换：删掉光标左侧 len 个字符、写入 text、把光标挪到新文本末尾。
     * 语音纠错/翻译/撤销都走这里，保证和面板自己的编辑行为一致。
     */
    private fun replaceInAskInput(len: Int, text: String): Boolean {
        val edit = ask.input ?: return false
        val editable = edit.text ?: return false
        val cur = edit.selectionEnd.coerceIn(0, editable.length)
        if (cur < len) return false
        editable.replace(cur - len, cur, text)
        edit.setSelection(cur - len + text.length)
        renderAskPanel()
        return true
    }

    // endregion
    // region 键盘绘制（键帽装配与触摸在 KeyboardView）

    private val kb by lazy { KeyboardView(kbHost) }

    private val kbHost: KeyboardView.Host = object : KeyboardView.Host {
        override fun context() = this@AiImeService
        override fun dp(v: Int) = this@AiImeService.dp(v)
        override val palette: SkinPalette get() = pal
        override fun chinese() = this@AiImeService.chinese
        override fun rows() = keyboardRows()
        override fun rowHeightPx() =
            dp(if (page == Page.LETTERS && layout != Prefs.LAYOUT_QWERTY) 52 else keyRowHeightDp)
        override fun tapFeedback(v: View) = this@AiImeService.tapFeedback(v)
        override fun onKey(action: KeyAction) = this@AiImeService.onKey(action)
        override fun clearAllText() = this@AiImeService.clearAllText()
        override fun moveCursor(steps: Int) = this@AiImeService.moveCursor(steps)
        override fun refreshCandidates() = this@AiImeService.refreshCandidates()
        override fun showSchemaPanel() = this@AiImeService.showSchemaPanel()
        override fun lockShift() {
            shift = true
            shiftLock = true
            applyShiftVisual()
            refreshCandidates()
        }
        override fun shift() = this@AiImeService.shift
        override fun shiftLock() = this@AiImeService.shiftLock
        override fun semiSlotActive() = semiSlotActive
        override fun spaceTalkEnabled() = voice.holdTalkAvailable()
        override fun startVoiceHold() = voice.startHold()
        override fun endVoiceHold() = voice.endHold()
        override fun symbolSwipeEnabled() = page == Page.SYMBOLS
        override fun swipeSymbolGroup(delta: Int) {
            if (page != Page.SYMBOLS) return
            // 「表情」不是字符网格，单独占一整页，所以不参与取模循环；
            // 但用户会顺着图标顺序往后滑，所以停在最后一个分类（箭头）再往后滑就进表情页，
            // 回来靠表情页底部的「‹ 返回」。
            val groups = SymbolGroup.values().filter { it != SymbolGroup.EMOJI }
            val from = groups.indexOf(symbolGroup)
            if (delta > 0 && from == groups.size - 1) {
                emojiSearching = false
                emojiQuery = ""
                page = Page.EMOJI
                renderKeyboard()
                return
            }
            val to = groups[((from + delta) % groups.size + groups.size) % groups.size]
            if (to == symbolGroup) return
            symbolGroup = to
            Prefs.symbolGroup = to.name
            renderKeyboard()
        }
    }

    private fun renderKeyboard() {
        val b = binding ?: run { Diag.e("renderKeyboard: binding=null"); return }
        builtHeightPct = Prefs.keyboardHeightPct
        kb.render(b, kbHost.rows(), kbHost.rowHeightPx())
        Diag.d("renderKeyboard done $page")
    }

    /** 当前页要画的键位数据；怎么铺成键帽在 [KeyboardView] */
    private fun keyboardRows(): List<RowSpec> = when (page) {
        Page.LETTERS -> if (layout == Prefs.LAYOUT_QWERTY) {
            KeyboardLayouts.letterRows(shift, chinese, enterLabel())
        } else {
            KeyboardLayouts.t9Rows(chinese, enterLabel())
        }
        Page.SYMBOLS -> KeyboardLayouts.symbolRows(symbolGroup, Prefs.recentSymbols)
        Page.EMOJI -> if (emojiSearching) {
            KeyboardLayouts.emojiSearchRows(emojiQuery, emojiSearchResults(), chinese, enterLabel())
        } else {
            KeyboardLayouts.emojiRows(chinese, enterLabel())
        }
    }

    /** 键帽装配与触摸在 KeyboardView；组合态换分号位时由它直接改那一格 */
    private fun updateSemiSlot() = kb.updateSemiSlot()

    private fun applyShiftVisual() = kb.applyShiftVisual()

    private fun tapFeedback(v: View) {
        KeyFeedback.tap(v.context)
    }


    private fun canUndoNow(): Boolean =
        undoText != null && System.currentTimeMillis() - undoAt < 3000

    /**
     * 撤销最近一次上屏。只删自己刚写进去的那段，
     * 且要求它此刻仍紧贴光标左侧，避免用户已经改过内容时误删。
     */
    private fun undoLastCommit() {
        // 面板里的内容不受 undoText 管理（commit() 早就 return 掉了），
        // 语音指令「撤销」只能按已上屏的语音文本回退
        if (editingInPanel()) {
            voice.undoInPanel()
            return
        }
        val text = undoText ?: return
        val ic = currentInputConnection ?: return
        runCatching {
            val et = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
                ?: return
            val full = et.text?.toString().orEmpty()
            // 有些 App 不提供选区信息（返回 -1），回退到文本末尾
            val cursor = when {
                et.selectionEnd in 1..full.length -> et.selectionEnd
                et.selectionStart in 1..full.length -> et.selectionStart
                else -> full.length
            }
            Diag.d("undo try: cursor=$cursor len=${full.length} text=\"$text\" full=\"${full.take(20)}\"")
            if (cursor < text.length || full.length < cursor) return
            if (full.substring(cursor - text.length, cursor) != text) {
                Diag.d("undo skip: 文本不匹配")
                return
            }
            undoText = null
            ic.beginBatchEdit()
            ic.deleteSurroundingText(text.length, 0)
            ic.endBatchEdit()
            // 撤销后联想词已失效
            predictList = emptyList()
            refreshCandidates()
        }.onFailure { Diag.e("undo failed", it) }
    }


    /** 按字符移动光标，越界自动夹紧 */
    private fun moveCursor(steps: Int) {
        val ic = currentInputConnection ?: return
        // 组合态下点光标键：先把当前候选上屏，再移动，
        // 相当于「这段打完了，我要回去改前面的字」
        if (RimeEngine.isComposing()) {
            RimeEngine.commitComposition()
            RimeEngine.takeCommit()?.let { commit(it) }
        }
        runCatching {
            val et = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) ?: return
            val text = et.text ?: return
            val pos = (et.selectionStart + steps).coerceIn(0, text.length)
            ic.setSelection(pos, pos)
        }
    }


    /**
     * ⇧ 的三态：关 → 一次性大写 → 锁定大写 → 关。
     *
     * 一次性只作用于下一格字母，出字后自动复位（见 [consumeOneShotShift]）；
     * 锁定靠连点两下或长按进入，再点一下退出。原来这里是纯开关（点一次就一直大写），
     * 键面又固定显示大写，用户很容易在不知情的情况下打出一整段大写。
     */
    private fun onShiftKey() {
        val now = SystemClock.uptimeMillis()
        when {
            shiftLock -> {
                shiftLock = false
                shift = false
            }
            // 连点第二下：从「下一格大写」升级成锁定
            shift && now - lastShiftTapAt <= SHIFT_DOUBLE_TAP_MS -> shiftLock = true
            // 隔了一会儿再点：当作取消，而不是原地不动
            shift -> shift = false
            else -> shift = true
        }
        lastShiftTapAt = now
        // 切大小写时先退出分号位，之后由 refreshCandidates 决定要不要换回来
        semiSlotActive = false
        updateSemiSlot()
        refreshCandidates()
    }

    /** 一次性大写：出过一格字母就复位；锁定态不动。 */
    private fun consumeOneShotShift() {
        if (!shift || shiftLock) return
        shift = false
        // 组合态下这格已经让给分号了，别把 ⇧ 的底色涂到分号上
        if (!semiSlotActive) applyShiftVisual()
    }



    private fun enterLabel(): String {
        val options = currentInputEditorInfo?.imeOptions ?: 0
        val action = options and EditorInfo.IME_MASK_ACTION
        return when (action) {
            EditorInfo.IME_ACTION_SEND -> "发送"
            EditorInfo.IME_ACTION_SEARCH -> "搜索"
            EditorInfo.IME_ACTION_GO -> "前往"
            EditorInfo.IME_ACTION_DONE -> "完成"
            EditorInfo.IME_ACTION_NEXT -> "下一项"
            else -> if (isMultiline()) "换行" else "发送"
        }
    }

    private fun isMultiline(): Boolean {
        val type = currentInputEditorInfo?.inputType ?: return false
        return type and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
    }


    /** 设置页改了布局/方案后，下一次刷新立刻跟上，不用等重新弹键盘。 */
    private fun syncLayoutIfNeeded() {
        val want = Prefs.keyboardLayout
        val wantHeight = Prefs.keyboardHeightPct
        if (want == layout && wantHeight == builtHeightPct) return
        layout = want
        Diag.d("layout changed $layout -> $want, height $builtHeightPct -> $wantHeight")
        applyLayoutSchema()
        renderKeyboard()
    }

    /** 九宫格对应的 Rime 方案；切回全键盘时恢复用户原来的方案。 */
    private fun applyLayoutSchema() {
        if (!RimeEngine.isReady) return
        val current = RimeEngine.currentSchema()
        Diag.d("applyLayoutSchema layout=$layout current=$current")
        when (layout) {
            Prefs.LAYOUT_T9 -> if (current != "t9_pinyin") {
                if (!current.startsWith("t9")) Prefs.schemaBeforeT9 = current
                RimeEngine.selectSchema("t9_pinyin")
            }
            Prefs.LAYOUT_T9_WUBI -> if (current != "t9_wubi") {
                if (!current.startsWith("t9")) Prefs.schemaBeforeT9 = current
                RimeEngine.selectSchema("t9_wubi")
            }
            else -> if (current.startsWith("t9")) {
                val back = Prefs.schemaBeforeT9
                RimeEngine.selectSchema(if (back.startsWith("t9") || back.isEmpty()) Prefs.DEFAULT_SCHEMA else back)
            }
        }
    }





    // endregion

    // region 按键行为

    /**
     * 清空输入框全部内容：先清掉输入法自己的组合态，
     * 再按光标前后分别删除，兼容光标停在中间的情况。
     */
    private fun clearAllText() {
        // 光标在面板输入框里就清面板，在宿主输入框里就清宿主，跟着光标走
        if (editingInPanel()) {
            if (RimeEngine.isComposing()) {
                RimeEngine.clearComposition()
                refreshCandidates()
            }
            ask.input?.setText("")
            renderAskPanel()
            return
        }
        val ic = currentInputConnection ?: return
        if (RimeEngine.isComposing()) {
            RimeEngine.clearComposition()
            refreshCandidates()
        }
        runCatching {
            val et = ic.getExtractedText(
                android.view.inputmethod.ExtractedTextRequest(), 0
            )
            val len = et?.text?.length ?: 0
            if (len <= 0) {
                // 拿不到全文时兜底：先试 App 全选，再不行就大范围删除
                val ok = runCatching {
                    ic.performContextMenuAction(android.R.id.selectAll)
                }.getOrDefault(false)
                if (ok) {
                    ic.commitText("", 1)
                } else {
                    ic.beginBatchEdit()
                    ic.deleteSurroundingText(5000, 5000)
                    ic.endBatchEdit()
                }
                return@runCatching
            }
            val sel = (et?.selectionStart ?: len).coerceIn(0, len)
            ic.beginBatchEdit()
            if (sel > 0) ic.deleteSurroundingText(sel, 0)
            val after = len - sel
            if (after > 0) ic.deleteSurroundingText(0, after)
            ic.endBatchEdit()
        }.onFailure {
            Diag.e("clearAllText failed", it)
        }
        refreshCandidates()
    }

    private fun onKey(action: KeyAction) {
        // 一开始打字就把引导气泡收走：它压在键位上，别挡着敲字
        binding?.let { hideToolsHint(it) }
        if (emojiSearching && page == Page.EMOJI) {
            when (action) {
                is KeyAction.Text -> { onEmojiSearchText(action.value); return }
                is KeyAction.EmojiPick -> {
                    // 选中就上屏，然后退回表情网格：搜索只为了找这一个
                    onText(action.value)
                    emojiSearching = false
                    emojiQuery = ""
                    renderKeyboard()
                    return
                }
                KeyAction.Delete -> { onEmojiSearchDelete(); return }
                KeyAction.EmojiSearch -> return
                KeyAction.EmojiSearchClear -> {
                    emojiSearching = false
                    emojiQuery = ""
                    renderKeyboard()
                    return
                }
                KeyAction.Space -> {
                    emojiSearching = false
                    emojiQuery = ""
                    renderKeyboard()
                    onSpace()
                    return
                }
                KeyAction.Enter -> {
                    emojiSearching = false
                    emojiQuery = ""
                    renderKeyboard()
                }
                KeyAction.ToLetters -> {
                    emojiSearching = false
                    emojiQuery = ""
                    page = Page.LETTERS
                    renderKeyboard()
                    return
                }
                is KeyAction.ToSymbols -> {
                    emojiSearching = false
                    emojiQuery = ""
                    page = Page.SYMBOLS
                    action.group?.let { symbolGroup = it }
                    renderKeyboard()
                    return
                }
                KeyAction.Noop -> return
                else -> Unit
            }
        }
        when (action) {
            is KeyAction.EmojiPick -> onText(action.value)
            is KeyAction.Text -> {
                // 大小写在按下的这一刻才定：键位是建键盘时生成的，不能提前烘死
                val raw = action.value
                val text = if (shift && raw.length == 1 && raw[0] in 'a'..'z') {
                    raw.uppercase()
                } else {
                    raw
                }
                onText(text)
                // 符号页按下的符号记进「最近使用」，下次进符号页直接就在第一屏
                if (page == Page.SYMBOLS) rememberSymbol(text)
                // 一次性大写只作用于这一格字母，标点、符号不消耗它
                if (text.length == 1 && text[0].isLetter()) consumeOneShotShift()
            }
            KeyAction.Space -> onSpace()
            KeyAction.Shift -> onShiftKey()
            KeyAction.Delete -> deleteBackward()
            KeyAction.Enter -> {
                // 光标在面板里：回车＝发送问题；光标在宿主里：回车就该是宿主的动作
                if (editingInPanel()) {
                    if (RimeEngine.isComposing()) {
                        RimeEngine.commitComposition()
                        RimeEngine.takeCommit()?.let { commit(it) }
                    }
                    sendAskQuestion()
                    return
                }
                if (RimeEngine.isComposing()) {
                    RimeEngine.commitComposition()
                    RimeEngine.takeCommit()?.let { commit(it) }
                    refreshCandidates()
                }
                sendEnter()
            }
            is KeyAction.ToSymbols -> {
                page = Page.SYMBOLS
                val target = action.group
                if (target != null) {
                    // 「123」这类带方向的入口：直接落到它对应的分类，并记住
                    symbolGroup = target
                    Prefs.symbolGroup = target.name
                } else if (symbolGroup == SymbolGroup.RECENT && Prefs.recentSymbols.isEmpty()) {
                    // 最近一屏还空着就别停在那儿，直接给中文标点
                    symbolGroup = SymbolGroup.CHINESE
                }
                renderKeyboard()
            }
            KeyAction.ToLetters -> {
                page = Page.LETTERS
                renderKeyboard()
            }
            KeyAction.ToEmoji -> {
                page = Page.EMOJI
                renderKeyboard()
            }
            is KeyAction.SymbolTab -> {
                // 「表情」不是字符网格，点了直接整页切到表情页；
                // 其余分类照旧改当前分类并重画符号页
                if (action.group == SymbolGroup.EMOJI) {
                    emojiSearching = false
                    emojiQuery = ""
                    page = Page.EMOJI
                    renderKeyboard()
                } else {
                    symbolGroup = action.group
                    Prefs.symbolGroup = action.group.name
                    renderKeyboard()
                }
            }
            KeyAction.ToggleChinese -> {
                chinese = !chinese
                Prefs.chineseMode = chinese
                RimeEngine.setAscii(!chinese)
                if (!chinese) {
                    RimeEngine.clearComposition()
                    // 切到英文时缓存里的字母就该原样上屏
                    if (pendingKeys.isNotEmpty()) {
                        commit(pendingKeys.toString())
                        pendingKeys.setLength(0)
                    }
                }
                semiSlotActive = false
                renderKeyboard()
                refreshCandidates()
            }
            KeyAction.Spacer -> Unit
            KeyAction.EmojiSearch -> {
                emojiSearching = true
                emojiQuery = ""
                renderKeyboard()
            }
            KeyAction.EmojiSearchClear -> Unit
            KeyAction.Noop -> Unit
        }
    }

    /** 表情搜索：只接受字母/数字（拼音/英文关键词），追加后重渲染。 */
    private fun onEmojiSearchText(text: String) {
        val next = EmojiQuery.append(emojiQuery, text)
        if (next == emojiQuery) return
        emojiQuery = next
        renderKeyboard()
    }

    private fun onEmojiSearchDelete() {
        val next = EmojiQuery.dropLast(emojiQuery)
        if (next == emojiQuery) return
        emojiQuery = next
        renderKeyboard()
    }

    private fun emojiSearchResults(): List<String> = EmojiSearch.search(emojiQuery, limit = 30)

    /**
     * 记一个「最近使用」符号：插到最前、去重、最多 30 个。
     * 只在符号页里记，字母、表情、候选词都不算。
     */
    private fun rememberSymbol(symbol: String) {
        if (symbol.isEmpty() || symbol.length > 2) return
        val list = Prefs.recentSymbols.toMutableList()
        list.remove(symbol)
        list.add(0, symbol)
        Prefs.recentSymbols = list.take(30)
    }

    private fun onText(text: String) {
        binding?.let { hideToolsHint(it) }
        // emoji 是代理对，逐 char 喂给 Rime 只会被当成乱码，直接上屏
        if (text.any { it.isSurrogate() }) {
            commit(text)
            return
        }
        // 符号页的每个键都是「字面字符」，不该过拼音引擎。
        // 数字送进 Rime 会被当成编码攒进组合串（候选栏一直显示拼音状态、字不落进输入框），
        // 罗马数字 Ⅰ Ⅱ Ⅹ 这类字母键更会被当成拼音开头。所以这里直接上屏：
        // 组合态先把手里的拼音结掉，再落这个字符，避免半截编码留在引擎里。
        if (page == Page.SYMBOLS) {
            if (RimeEngine.isComposing()) {
                RimeEngine.commitComposition()
                RimeEngine.takeCommit()?.let { commit(it) }
            }
            commit(text)
            refreshCandidates()
            return
        }
        // 引擎未就绪（部署中或上次部署失败）：先把字母攒起来。
        // 原来只有 PREPARING 才缓存，FAILED 时直接把拼音当英文上屏，
        // 用户看到的就是「键盘打不出中文」，还以为按键丢了。
        if (chinese && !RimeEngine.isReady) {
            if (pendingKeys.length >= MAX_PENDING_KEYS) {
                pendingKeys.delete(0, pendingKeys.length - MAX_PENDING_KEYS + 1)
            }
            pendingKeys.append(text)
            refreshCandidates()
            return
        }
        if (!chinese || shift) {
            commit(text)
            return
        }
        // 组合态里如果已经攒了一长串且一个候选都没有，说明这串编码是废的
        // （乱按、切方案残留、部署期补喂了超长串都会这样）。Rime 不会自己丢，
        // 后续每个字母都追加上去，候选永远是 0，用户看到的就是「按了没反应」。
        // 正常拼音/双拼/五笔单段编码 <= 6，12 已经是两倍余量，
        // 且只在候选确实为空时才清，不误伤有候选的整句输入。
        // 不要用 isComposing()：它读 getRimeStatus().composing，脏串状态下经常是 false，
        // 但 composition() 里其实还挂着那串废码，门槛就永远进不去。
        // rawInput 走 getRimeRawInput，比 preedit()/composition() 轻。
        val raw = RimeEngine.rawInput()
        if (raw.length >= MAX_STALE_PREEDIT && RimeEngine.composition()?.candidates.isNullOrEmpty()) {
            Diag.d("drop stale composition: len=${raw.length}")
            RimeEngine.clearComposition()
        }
        var handled = false
        val tKey = System.nanoTime()
        text.forEach { ch ->
            if (RimeEngine.typeChar(ch)) handled = true
        }
        Perf.mark("rime.key", tKey)
        val committed = RimeEngine.takeCommit()
        when {
            committed != null -> commit(committed)
            !handled -> {
                // Rime 不认这个键。组合态下必须先把它手里那半截拼音上屏，
                // 否则组合串留在引擎里、后面的字母再也拼不进去，整串就散成原文
                if (RimeEngine.isComposing()) {
                    RimeEngine.commitComposition()
                    RimeEngine.takeCommit()?.let { commit(it) }
                }
                // punctuator 漏掉了分号（逗号句号都正常），中文模式下自己补全角，
                // 否则中文里会蹦出半角 ;
                commit(if (text == ";") "；" else text)
            }
        }
        // 注意：不要直接把 preedit()/composition() 拼进 Diag.d 的参数里。
        // 字符串是调用前就拼好的，release 包里 Diag.d 虽然直接 return，
        // 这两次 JNI（每次都把整页候选序列化回来）照样跑，等于每次按键白烧几毫秒。
        if (BuildConfig.DEBUG) {
            Diag.d(
                "onText '$text' ready=${RimeEngine.isReady} chinese=$chinese handled=$handled " +
                    "preedit='${RimeEngine.preedit()}' cands=${RimeEngine.composition()?.candidates?.size ?: -1}"
            )
        }
        val tBar = System.nanoTime()
        refreshCandidates()
        Perf.mark("ui.bar", tBar)
        // 边打边补全：组合态里停一下就去问下一句怎么接（节流、丢弃都交给 SmartCompose）。
        // 判组合态不能用 isComposing()——脏串时它常是 false，rawInput() 才靠得住。
        val rawComposing = if (chinese) RimeEngine.rawInput() else ""
        smart.onTyping(rawComposing)
    }

    private fun onSpace() {
        when (SpacePolicy.decide(
            pendingNotEmpty = pendingKeys.isNotEmpty(),
            chinese = chinese,
            engineReady = RimeEngine.isReady,
            composing = RimeEngine.isComposing()
        )) {
            // 引擎还没就绪：空格先记下来，等 flush 时按正常空格语义选首候选
            SpacePolicy.Act.BUFFER -> {
                pendingKeys.append(' ')
                refreshCandidates()
            }
            SpacePolicy.Act.PICK_TOP -> {
                val comp = RimeEngine.composition()
                // 候选顺序被「上次选过的词」重排过：空格必须跟上屏时看到的第一项一致，
                // 不然用户看着「你」在第一，空格却上屏了 Rime 原本的第一
                val pickCode = RimeEngine.rawInput()
                val top = if (comp != null) orderCandidates(comp.candidates, pickCode).firstOrNull() else null
                // 空格不算一次「选择」：记忆里的次数只统计用户手动点选，
                // 否则连按空格会把记忆里的词次数刷上天，再选别的也压不下去
                if (top != null && top.pageIndex > 0) {
                    RimeEngine.selectOnPage(top.pageIndex)
                } else {
                    RimeEngine.input(RimeEngine.KEY_SPACE)
                }
                RimeEngine.takeCommit()?.let { commit(it) }
                refreshCandidates()
            }
            SpacePolicy.Act.PLAIN -> commit(" ")
        }
    }

    private fun commit(text: String) {
        // 手动打字了：上一段语音的「整理版 / 改写版」已经过期，收起来，
        // 否则下次组合结束又会顶到候选栏最前面
        if (text.isNotBlank()) voice.notifyUserTyped()
        // 光标在面板输入框里就写面板，否则写宿主——不能只看面板开没开
        if (editingInPanel()) {
            insertIntoAskInput(text)
            return
        }
        val tIpc = System.nanoTime()
        currentInputConnection?.commitText(text, 1)
        Perf.mark("commit.ipc", tIpc)
        val blank = text.isEmpty() || text.all { it.isWhitespace() }
        // 记录可撤销内容：太短的不值得记，长按删除也能删
        if (!blank) {
            undoText = text
            undoAt = System.currentTimeMillis()
            Diag.d("undo armed: \"$text\"")
            // 这里原来还有一句 handler.postDelayed({ refreshCandidates() }, 3100)，
            // 意图是「撤销有效期过后把候选栏刷一下」。但撤销按钮早已从候选栏挪进
            // 编辑工具面板（面板打开时现建的，自己会判断 canUndoNow），候选栏上根本没有
            // 依赖撤销状态的元素——这次刷新纯属空转，而且正好落在用户上屏后 3.1 秒
            // （往往就是下一个词打到一半）的时候，白白多一次 refreshCandidates
            // （实测 1~3ms，冷路径可到 10ms）。删掉。
            // undoText/undoAt 仍然保留，tools 面板的「撤销」照旧可用。
        } else {
            undoText = null
        }

        // 学习规则（前文、空格标记、什么词值得学）全在 CommitLearner 里，这里只管写盘
        learner.onCommit(text, chinese)?.let { learn ->
            val tRec = System.nanoTime()
            PredictEngine.record(learn.prev, learn.next)
            Perf.mark("commit.record", tRec)
            Diag.d("predict learn '${learn.prev}' -> '${learn.next}'")
        }

        // 上屏后触发下文联想（开关控制）
        if (chinese && Prefs.predictEnabled && !blank) {
            val tPred = System.nanoTime()
            predictList = PredictEngine.suggest(text.trim(), Prefs.predictCount)
            Perf.mark("commit.predict", tPred)
            Diag.d("commit \"$text\" predict=${predictList.joinToString("|")}")
        } else {
            predictList = emptyList()
        }
        // 前文变了，之前那条续写就对不上了
        smart.clear()
    }

    // 「长按可清空」提示：连续删除达到阈值才提醒一次
    private val deleteStreak = DeleteStreak()
    private var clearHintPending = false

    private var deletePulse: android.animation.ObjectAnimator? = null

    private fun countDeleteForHint() {
        // 键盘不可见、或者已经提示过，都别消耗这次机会
        val canHint = !Prefs.clearHintShown && keyboardVisible
        if (!deleteStreak.tick(System.currentTimeMillis(), canHint)) return
        clearHintPending = true
        Prefs.clearHintShown = true
        showClearHint()
    }

    /**
     * 提示「长按 ⌫ 可清空」。
     * 提示放在候选栏而不是 Toast：用户删字时视线在键盘上，
     * 候选栏就在键盘正上方，比屏幕中部的 Toast 更容易被看到。
     */
    private fun showClearHint() {
        if (!keyboardVisible) return
        bar.showStatusLine(getString(R.string.hint_long_press_delete))
        pulseDeleteKey()
        handler.postDelayed({
            if (binding != null) {
                clearHintPending = false
                refreshCandidates()
            }
        }, 3500)
    }

    /**
     * 删除键脉冲：背景切成主题色 + 透明度呼吸 3 次。
     * 只给文字提示的话，用户不一定注意到该按哪个键。
     */
    private fun pulseDeleteKey() {
        val key = kb.deleteKeyView() ?: return
        if (!key.isAttachedToWindow) return
        deletePulse?.cancel()
        key.background = SkinDrawables.keyAccentInset(pal)
        key.setTextColor(pal.onAccent)
        // 透明度呼吸 + 轻微放大，比单纯闪一下更容易被捕捉到
        val alphaAnim = android.animation.ObjectAnimator.ofFloat(key, "alpha", 1f, 0.72f, 1f)
        val scaleX = android.animation.ObjectAnimator.ofFloat(key, "scaleX", 1f, 1.08f, 1f)
        val scaleY = android.animation.ObjectAnimator.ofFloat(key, "scaleY", 1f, 1.08f, 1f)
        val set = android.animation.AnimatorSet().apply {
            playTogether(alphaAnim, scaleX, scaleY)
            duration = 430
        }
        // AnimatorSet 本身不支持 repeatCount，要落到每个子动画上
        set.childAnimations
            .filterIsInstance<android.animation.ObjectAnimator>()
            .forEach { it.repeatCount = 2 }
        set.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                key.alpha = 1f
                key.scaleX = 1f
                key.scaleY = 1f
                key.background = SkinDrawables.keyInset(pal)
                key.setTextColor(pal.onSurface)
            }
        })
        deletePulse = null
        runCatching { set.start() }
    }

    private fun deleteBackward() {
        countDeleteForHint()
        // 引擎就绪前的缓存：退格先退缓存里的字母
        if (pendingKeys.isNotEmpty()) {
            pendingKeys.setLength(pendingKeys.length - 1)
            refreshCandidates()
            return
        }
        if (editingInPanel() && !RimeEngine.isComposing()) {
            deleteFromAskInput()
            return
        }
        val ic = currentInputConnection ?: return
        if (chinese && RimeEngine.isReady && RimeEngine.isComposing()) {
            RimeEngine.input(RimeEngine.KEY_BACKSPACE)
            refreshCandidates()
            return
        }
        // 删字后上下文失效，清掉联想
        predictList = emptyList()
        if ((ic.getSelectedText(0)?.length ?: 0) > 0) {
            ic.commitText("", 1)
        } else {
            val before = runCatching { ic.getTextBeforeCursor(32, 0) }.getOrNull()
            ic.deleteSurroundingText(DeleteUnit.unitsBefore(before, 1), 0)
        }
        refreshCandidates()
    }

    private fun sendEnter() {
        // 光标在面板里：回车＝换行，不能走宿主的 editor action（会把微信消息直接发出去）
        if (editingInPanel()) {
            insertIntoAskInput("\n")
            return
        }
        if (!sendDefaultEditorAction(true)) {
            commit("\n")
        }
    }

    // endregion

    // region 建议

    /** 建议卡片：请求编排与渲染在 [SuggestionController]，这里只保留长按菜单（它要弹输入法自己的面板） */
    private val cards by lazy { SuggestionController(this, suggestionHost, scope) }

    private val suggestionHost = object : SuggestionController.Host {
        override val palette: SkinPalette get() = pal
        override fun dp(v: Int): Int = this@AiImeService.dp(v)
        override fun string(id: Int, vararg args: Any): String =
            if (args.isEmpty()) getString(id) else getString(id, *args)
        override fun toast(text: String) = this@AiImeService.toast(text)
        override fun list(): LinearLayout? = binding?.suggestList
        override fun progress(): View? = binding?.progress
        override fun tapFeedback(v: View) = this@AiImeService.tapFeedback(v)
        override fun pick(text: String) = commit(text)
        override fun replyActions(v: TextView) = showReplyActions(v)
        override fun openSettings() = this@AiImeService.openSettings()
        override fun draft(): String =
            currentInputConnection?.getTextBeforeCursor(120, 0)?.toString()?.trim().orEmpty()
        override fun promptAccess(onProceed: () -> Unit) = promptScreenAccess(onProceed)
        override fun accessEnabled(): Boolean = ScreenReaderService.isEnabled(this@AiImeService)
        override fun contextPlaceholderHint(): String = rail.placeholderHint()
        override fun contextHintAction(): (() -> Unit)? = rail.hintAction()
        override fun isSecureInput(): Boolean = secureInput
        override fun panelText(text: String, color: Int, sizeSp: Float): TextView =
            this@AiImeService.panelText(text, color, sizeSp)
    }

    private fun generate(manual: Boolean, skipAccessCheck: Boolean = false) =
        cards.generate(manual, skipAccessCheck)

    private fun renderSuggestions(list: List<String>) = cards.show(list)

    private fun showPlaceholder(text: String, onClick: (() -> Unit)? = null) =
        cards.placeholder(text, onClick)

    private fun showSetupPrompt() = cards.setupPrompt()
    /** 回复候选的长按菜单：复制，或按不同方向重写这一条 */
    private fun showReplyActions(view: TextView) {
        showPanelDialog(
            getString(R.string.reply_actions_title),
            view.text.toString().take(50),
            listOf(
                getString(R.string.reply_copy) to {
                    closePanel()
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("reply", view.text))
                    toast(getString(R.string.toast_copied))
                },
                getString(R.string.reply_rephrase) to {
                    closePanel()
                    handler.postDelayed({ rewriteChip(view, getString(R.string.reply_ask_rephrase)) }, 350)
                },
                getString(R.string.reply_shorter) to {
                    closePanel()
                    handler.postDelayed({ rewriteChip(view, getString(R.string.reply_ask_shorter)) }, 350)
                },
                getString(R.string.reply_formal) to {
                    closePanel()
                    handler.postDelayed({ rewriteChip(view, getString(R.string.reply_ask_formal)) }, 350)
                }
            )
        )
    }

    /** 就地把这一条回复替换成改写版；失败保持原样 */
    private fun rewriteChip(view: TextView, instruction: String) = cards.rewrite(view, instruction)

    // endregion

    /** 仅调试用：直接开/关手写面板（跳过 API Key 检查，方便看板式）。 */
    fun debugToggleHandwriting() {
        toggleHandwriting(skipConfigCheck = true)
    }

    /** 仅调试用：打开编辑工具面板（含「问一下 AI」）。 */
    fun debugOpenTools() {
        showEditTools()
    }

    /** 仅调试用：等同于点首次询问里的「允许」，验证能否一步跳到无障碍开关页。 */
    fun debugOpenAccessSettings() {
        openAccessibilitySettings()
    }

    /** 仅调试用：直接打开问 AI 面板。 */
    fun debugOpenAsk() {
        openAskPanel()
    }

    /** 仅调试用：打开候选网格。 */
    fun debugToggleExpand() {
        showCandidateGrid()
    }

    /** 仅调试用：等同于在方案面板点某一行，用来验证布局跟着方案一起切。 */
    fun debugSelectSchema(id: String) {
        val name = RimeEngine.schemas().firstOrNull { it.first == id }?.second ?: id
        selectSchemaFromPanel(id, name)
    }

    /** 仅调试用：绕开触摸注入限制，直接喂按键（等同依次点按字母键）。 */
    fun debugType(text: String) {
        text.forEach { onText(it.toString()) }
    }

    /** 仅调试用：直接上屏一段文字，用来复现上屏序列（空格也算一次上屏）。 */
    fun debugCommit(text: String) {
        commit(text)
        refreshCandidates()
    }

    /** 仅调试用：把按键链路耗时统计写到 filesDir/perf.txt（logcat 读不到时的唯一出口）。 */
    fun debugDumpPerf(): String {
        val path = Perf.dump(filesDir)
        Diag.d("perf dumped: $path")
        return path
    }

    /** 仅调试用：清空组合串（配合 debugPick 做「选字 → 重打」的验证）。 */
    fun debugClear() {
        RimeEngine.clearComposition()
        refreshCandidates()
        Diag.d("debugClear preedit='${RimeEngine.preedit()}'")
    }

    /** 仅调试用：选中当前页第 index 个候选上屏，等同点候选。 */
    fun debugPick(index: Int) {
        if (!RimeEngine.isComposing()) {
            Diag.d("debugPick skipped: not composing")
            return
        }
        // 走和真实点击一样的路径：先记「这个编码下选了这个词」，再上屏
        val comp = RimeEngine.composition()
        val code = RimeEngine.rawInput()
        val picked = comp?.candidates?.firstOrNull { it.pageIndex == index }?.text.orEmpty()
        Diag.d("debugPick idx=$index code='$code' picked='$picked'")
        if (picked.isNotEmpty()) rememberPick(code, picked)
        RimeEngine.selectOnPage(index)
        RimeEngine.takeCommit()?.let { commit(it) }
        refreshCandidates()
        Diag.d(
            "debugPick $index committed='$undoText' predict=${predictList.size} " +
                "composing=${RimeEngine.isComposing()}"
        )
    }

    /** 仅调试用：模拟检测到新版本，验证顶部更新条的排版；不发网络请求。 */
    fun debugShowUpdate(version: String) {
        val b = binding ?: return
        val fake = Updater.Info(
            versionCode = 999,
            versionName = version.ifBlank { "9.9.9" },
            apkUrl = "",
            changelog = "调试用更新条",
            force = false,
            sizeBytes = 0,
            sha256 = ""
        )
        Updater.cachedLatest = fake
        handler.post { update.render(fake) }
        Diag.d("debug update bar shown ${fake.displayName}")
    }

    /**
     * 仅调试用：把候选栏的显隐与各行高度打出来，免截图判断有没有残留空行。
     *
     * 除了写 logcat，还会落到 files/bar.txt —— 本机（iQOO Z1）的 logcat 是空的，
     * 只写日志等于什么都看不到，排布局问题只能靠 run-as 读文件。
     */
    fun debugDumpBar() {
        if (!bar.isReady()) return
        val lines = StringBuilder()
        // 顺便打出「重排后」的候选顺序，验证记忆有没有把上次选的字提到第一位
        RimeEngine.composition()?.let { comp ->
            val pickCode = RimeEngine.rawInput()
            val ordered = orderCandidates(comp.candidates, pickCode)
            lines.append("ORDER code='").append(pickCode).append("' → ")
                .append(ordered.take(8).joinToString("|") { "${it.text}@${it.pageIndex}" })
                .append('\n')
        }
        lines.append("BAR ${bar.debugState()}")
            .append('\n')
        // 顶部两行状态栏：确认提示行拿到的宽度够、没被省略号吃掉
        val sb = binding
        if (sb != null) {
            val ctx = sb.ctxText
            val cut = ctx.layout?.let { if (it.lineCount > 0) it.getEllipsisCount(0) else 0 } ?: -1
            lines.append("STATUS h=${sb.statusBar.height} hintH=${sb.hintRow.height} ")
                .append("actionH=${sb.actionRow.height} ctxW=${ctx.width} ")
                .append("ctxLen=${ctx.text.length} ellipsis=$cut accW=${sb.accText.width}\n")
            // 密度和两块层的实测高度：换布局后核对「48dp 是否真的等于两块内容之和」
            lines.append(
                "GEOM density=${resources.displayMetrics.density} " +
                    bar.debugGeometry() + " " +
                    "rootH=${sb.root.height} kbH=${sb.kbColumn.height}\n"
            )
        }
        Diag.d(lines.toString())
        runCatching { java.io.File(filesDir, "bar.txt").writeText(lines.toString()) }
    }

    // region 问 AI 面板（视图与流式渲染在 AskPanel，这里只管图片中转与收编）

    private val ask by lazy { AskPanel(this, askHost, scope) }

    private val askHost = object : AskPanel.Host {
        override val palette: SkinPalette get() = pal
        override fun dp(v: Int): Int = this@AiImeService.dp(v)
        override fun string(id: Int, vararg args: Any): String =
            if (args.isEmpty()) getString(id) else getString(id, *args)
        override fun toast(text: String) = this@AiImeService.toast(text)
        override fun button(label: String, accent: Boolean, onClick: () -> Unit): TextView =
            hwButton(label, accent, onClick)
        override fun buttonParams(weight: Float): LinearLayout.LayoutParams = btnParams(weight)
        override fun text(text: String, color: Int, sizeSp: Float): TextView =
            panelText(text, color, sizeSp)
        override fun setAskMode(on: Boolean) {
            askMode = on
            if (!on) askCursor = false
        }
        override fun markCursorFocus() {
            askCursor = true
            askCursorGuardAt = System.currentTimeMillis()
        }
        override fun commitText(text: String) {
            currentInputConnection?.commitText(text, 1)
        }
        override fun clearComposition() = RimeEngine.clearComposition()
        override fun refreshCandidates() {
            this@AiImeService.refreshCandidates()
        }
        override fun postUi(block: () -> Unit) {
            handler.post { block() }
        }
        override fun imageUrl(): String? = askImage.url
        override fun clearImage(silent: Boolean) = clearAskImage(silent)
        override fun startImagePick() = startAskImagePick(true)
        override fun renderImage() {
            askImageHost.refreshIndicators()
        }
        override fun safeUnitsBefore(text: CharSequence?, fallback: Int) =
            DeleteUnit.unitsBefore(text, fallback)
    }

    private fun setupAskPanel(b: ViewKeyboardBinding) = ask.setup(b.kbColumn, b.keyboardPane)

    private fun openAskPanel(prefill: String = "") {
        // 相册选图时面板可能还没建好/已收起，取回寄存在那儿的图。
        // 这种情况 AskImageHolder 已经拿着草稿把面板开好了，别再拿 prefill 覆盖它。
        AiImage.takePending()?.let {
            onAskImagePicked(it)
            if (askImage.hasRestorePending()) return
        }
        ask.open(prefill)
    }

    private fun closeAskPanel() = ask.close()

    private fun renderAskCtx() = ask.renderCtx()

    private fun renderAskPanel() = ask.render()

    private fun sendAskQuestion() = ask.send()

    private fun insertIntoAskInput(text: String) = ask.insert(text)

    private fun deleteFromAskInput() = ask.delete()

    /** Service 拿不到相册的 onActivityResult，借透明 Activity 中转 */
    private fun startAskImagePick(panel: Boolean) {
        askImage.start(panel)
    }

    private val askImageHost: AskImageHolder.Host = object : AskImageHolder.Host {
        override fun launchPicker() {
            runCatching {
                startActivity(Intent(this@AiImeService, ImagePickActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }.onFailure { toast(getString(R.string.ask_ai_image_fail)) }
        }

        override fun panelDraft(): String = ask.input?.text?.toString().orEmpty()

        override fun openPanel(draft: String) = openAskPanel(draft)

        override fun resendWithImage(provider: Provider) {
            val q = askStream.lastQuestion().ifBlank { getString(R.string.ask_ai_image_prompt) }
            askStream.resend(q, provider)
        }

        override fun lastOrActiveProvider(): Provider? =
            askStream.lastProvider() ?: Prefs.activeProvider()

        override fun refreshIndicators() {
            ask.refreshImageIndicator()
            askStream.refreshImageButton()
        }

        override fun toast(resId: Int) = this@AiImeService.toast(getString(resId))
    }

    /** 相册回传图片：交给 AskImageHolder，它按目标面板决定是开面板还是重发 */
    fun onAskImagePicked(dataUrl: String): Boolean {
        askImage.accepted(dataUrl)
        return true
    }

    private fun clearAskImage(silent: Boolean = false) = askImage.clear(silent)

    // endregion
    // region 手写（视图树在 HandwritingPanel）

    private val hw by lazy { HandwritingPanel(this, handwritingHost, scope) }

    private val handwritingHost = object : HandwritingPanel.Host {
        override val palette: SkinPalette get() = pal
        override fun dp(v: Int): Int = this@AiImeService.dp(v)
        override fun string(id: Int, vararg args: Any): String =
            if (args.isEmpty()) getString(id) else getString(id, *args)
        override fun button(label: String, accent: Boolean, onClick: () -> Unit): TextView =
            hwButton(label, accent, onClick)
        override fun toast(text: String) = this@AiImeService.toast(text)
        override fun openKeySettings() = openSettings(scrollTo = SETTINGS_ANCHOR_HW)
        override fun commit(text: String) {
            this@AiImeService.commit(text)
        }
        override fun setKeyboardLayerVisible(visible: Boolean) {
            binding?.keyboardPane?.visibility = if (visible) View.VISIBLE else View.GONE
        }
        override fun onBarSwap(showBar: Boolean) = applyBarSwap(showBar)
        override fun refreshCandidates() {
            this@AiImeService.refreshCandidates()
        }
    }

    private fun toggleHandwriting(
        show: Boolean = !hw.isShowing,
        skipConfigCheck: Boolean = false
    ) = hw.toggle(show, skipConfigCheck)

    // endregion
    /** 面板底部按钮的统一布局参数：等分宽度 + 左右 4dp 间距（手写面板与问 AI 面板共用）。 */
    private fun btnParams(weight: Float = 1f) =
        LinearLayout.LayoutParams(0, dp(36), weight).apply {
            marginStart = dp(4)
            marginEnd = dp(4)
        }

    private fun hwButton(label: String, accent: Boolean = false, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setTextColor(if (accent) pal.onAccent else pal.onSurface)
            background = if (accent) SkinDrawables.keyAccent(pal) else SkinDrawables.key(pal)
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                // 同色按钮靠太近会粘成一块，留 8dp 让边界清楚
                marginStart = dp(4)
                marginEnd = dp(4)
            }
            setOnClickListener {
                tapFeedback(it)
                onClick()
            }
        }
    /** 手写可用的视觉模型：复用智谱通道（百度 AK/SK 优先，那条路不走模型） */
    private fun handwritingVisionProvider(): Provider? =
        HandwritingPanel.visionProvider(Prefs.activeProvider())

    // region 候选栏（视图与渲染在 CandidateBar）

    private val bar by lazy { CandidateBar(barHost, chips) }

    private val barHost = object : CandidateBar.Host {
        override val palette: SkinPalette get() = pal
        override fun context() = this@AiImeService
        override fun dp(v: Int) = this@AiImeService.dp(v)
        override fun string(id: Int, vararg args: Any) =
            if (args.isEmpty()) getString(id) else getString(id, *args)
        override fun color(id: Int) = ContextCompat.getColor(this@AiImeService, id)
        override fun tapFeedback(v: View) = this@AiImeService.tapFeedback(v)
        override fun commit(text: String) = this@AiImeService.commit(text)
        override fun keyboardVisible() = this@AiImeService.keyboardVisible
        override fun chinese() = this@AiImeService.chinese
        override fun layoutId() = layout
        override fun pendingKeysText() = pendingKeys.toString()
        override fun flushPendingKeys() = this@AiImeService.flushPendingKeys()
        override fun clearHintPending() = clearHintPending
        override fun voiceStatus() = voice.status
        override fun voiceFix() = voice.fix
        override fun voiceAlts() = voice.alts
        override fun applyVoiceAlt(text: String) = voice.applyAlt(text)
        override fun applyVoiceFix(fix: String) = voice.applyFix(fix)
        override fun dropVoiceFix() = voice.dropFix()
        override fun predictList() = predictList
        override fun clearPredict() {
            predictList = emptyList()
        }
        override fun smartSuggestion(): String? = smart.suggestion
        override fun smartPending(): Boolean = smart.pending
        override fun smartBusy(): Boolean = smart.busy
        override fun applySmartCompose() {
            val text = smart.take() ?: return
            commit(text)
            refreshCandidates()
        }
        override fun showGrid() = showCandidateGrid()
        override fun syncSemiSlot(composing: Boolean) {
            // 组合开始/结束时左下角要在 ⇧ 和 ; 之间切换：只改这一格，不重建键盘
            val wantSemi = keyboardVisible && chinese && !shift && composing
            if (wantSemi != semiSlotActive) {
                semiSlotActive = wantSemi
                updateSemiSlot()
            }
        }
    }

    private fun setupCandidateBar(b: ViewKeyboardBinding) = bar.setup(b)

    // region AI 边打边补全

    /** 续写建议的调度器；请求、节流、丢弃过期结果都在里面，这里只接上系统资源 */
    private val smart: SmartCompose by lazy { SmartCompose(smartHost) }

    /** 停一下再问用的定时器；重排前先撤掉上一次 */
    private var smartTask: (() -> Unit)? = null
    private val smartTick = Runnable { smartTask?.invoke() }

    private val smartHost: SmartCompose.Host = object : SmartCompose.Host {
        override fun enabled(): Boolean =
            Prefs.smartCompose && !secureInput && Prefs.activeProvider()?.ready == true

        override fun minIntervalMs(): Long =
            // 试用通道同一 IP 45 秒才放一次，按 4 秒去问只会每次拿到 402；
            // 自己的 Key 没有这个限制，保持跟手
            if (Prefs.activeProvider()?.type == ProviderType.TRIAL) 45_000L
            else SmartCompose.MIN_INTERVAL_MS

        override fun contextBefore(): String {
            val before = runCatching {
                currentInputConnection?.getTextBeforeCursor(240, 0)?.toString()
            }.getOrNull().orEmpty()
            // 组合串（拼音/preedit）也挂在光标前，续写要看的是真正上屏的中文，
            // 末尾那串字母与分隔符要抹掉
            val typed = before.replace(Regex("[A-Za-z'’ ]+$"), "").trim()
            if (typed.length >= SmartCompose.MIN_CONTEXT) return typed.takeLast(200)
            // 聊天输入框本来就是空的，对方的话在屏幕上——只在输入框里找前文，
            // 就等于「第一次用永远不出补全」。所以这里用读屏拿到的可见文字兜底。
            // 草稿那几行要剔掉，否则模型会把用户正打的字当成上文再复述一遍。
            val ctx = ScreenContextStore.current ?: return typed
            val draft = ctx.draft.trim()
            val screen = ctx.lines
                .filter { l -> l.isNotBlank() && (draft.isEmpty() || l.trim() != draft) }
                .takeLast(6)
                .joinToString(" ")
                .trim()
            // 屏幕上也几乎没字（纯空白页）就别问，模型只会瞎编
            if (screen.length < SmartCompose.MIN_CONTEXT) return typed
            return (typed + " " + screen).trim().takeLast(200)
        }

        override fun request(context: String, done: (String?) -> Unit) {
            val p = Prefs.activeProvider()
            if (p == null || !p.ready) {
                done(null)
                return
            }
            // 网络请求不能占主线程：候选栏是按键路径上的东西，卡住就是打字卡住
            Thread {
                val raw = runCatching {
                    AiClient.chat(
                        p,
                        SMART_SYSTEM,
                        "已有内容：$context",
                        maxTokens = 40,
                        temperature = 0.9
                    )
                }.getOrNull()
                handler.post { done(raw) }
            }.apply { isDaemon = true }.start()
        }

        override fun onChanged(text: String?) {
            if (keyboardVisible) refreshCandidates()
        }

        override fun schedule(delayMs: Long, task: () -> Unit) {
            smartTask = task
            handler.removeCallbacks(smartTick)
            handler.postDelayed(smartTick, delayMs)
        }

        override fun cancelScheduled() {
            handler.removeCallbacks(smartTick)
            smartTask = null
        }
    }

    // endregion

    private fun refreshCandidates(pageTurn: Boolean = false, forward: Boolean = true) {
        // 打点包一层：内部有 6 个 return，逐个加 mark 容易漏，这里用 wrapper 保证覆盖全部分支。
        val tAll = System.nanoTime()
        bar.refresh(pageTurn, forward)
        Perf.mark("ui.refresh", tAll)
    }

    private fun applyBarSwap(showBar: Boolean) = bar.applySwap(showBar)

    /** 候选栏是否正占着状态区的位置（诊断日志用） */
    private val barSwapActive get() = bar.swapActive

    // endregion

    // region 候选 chip 复用

    /** 候选格池：复用逻辑与样式在 [ChipPool]，这里只接上屏行为 */
    private val chips by lazy {
        ChipPool(
            this, { pal }, { dp(it) },
            { spec, v -> onChipClick(spec, v) },
            { spec, _ -> onChipLongClick(spec) }
        )
    }

    /**
     * 长按候选：只对拼音候选生效——「这个词我永远不打」，屏蔽掉。
     * 联想 / 短语 / 续写不走这条，免得误删自己配的短语。
     */
    private fun onChipLongClick(spec: ChipSpec): Boolean {
        if (spec.kind != ChipKind.CANDIDATE) return false
        if (spec.code.isBlank() || spec.text.isBlank()) return false
        CandidateMemory.block(RimeEngine.currentSchema(), spec.code, spec.text)
        toast(getString(R.string.candidate_forgotten, spec.text))
        refreshCandidates()
        return true
    }

    private fun onChipClick(spec: ChipSpec, v: View) {
        tapFeedback(v)
        when (spec.kind) {
            // 联想候选直接上屏；习惯记录统一在 commit 里做，避免同一次选择计两次
            ChipKind.PREDICT -> commit(spec.text)
            ChipKind.PHRASE -> {
                RimeEngine.clearComposition()
                commit(spec.text)
                predictList = emptyList()
            }
            else -> if (RimeEngine.isComposing()) {
                // 拼音候选：记下这次选择，再交给 Rime 上屏
                rememberPick(spec.code, spec.text)
                RimeEngine.selectOnPage(spec.index)
                RimeEngine.takeCommit()?.let { t -> commit(t) }
            }
        }
        refreshCandidates()
    }

    // endregion

    /**
     * 把「同一编码下用户选过的词」提到候选最前面（实现在 [CandidateBar.orderCandidates]）。
     *
     * 只在当前页内重排，candidate.pageIndex 原样保留：上屏还是按 Rime 的原始下标选，
     * 顺序变了也不会点错字。
     */
    private fun orderCandidates(
        list: List<RimeEngine.Candidate>,
        code: String
    ): List<RimeEngine.Candidate> = CandidateBar.orderCandidates(list, code)

    /** 记住「编码 [code] 下选了 [word]」，下次同编码它排第一。 */
    private fun rememberPick(code: String, word: String) = CandidateBar.rememberPick(code, word)


    /**
     * 「工具」按钮的一次性引导：第一行按钮太小，光看文字还是猜不到里面有什么，
     * 所以第一次弹键盘时在按钮下方浮一个气泡点名里面装的东西。
     * 出现即写标记（不等用户点掉），避免被当成每次都弹的广告。
     */
    private fun showToolsHintOnce(b: ViewKeyboardBinding) {
        if (Prefs.toolsHintSeen) return
        if (b.toolsHint.visibility == View.VISIBLE) return
        val anchor = b.btnTools
        val hostW = b.root.width
        // 尺寸还没量完就等下一帧：输入法窗口第一次 traversal 比 onCreateInputView 晚，
        // 直接读 width 常常是 0。最多等 20 帧，之后放弃——不能为了一个气泡拖住打字。
        if (hostW == 0 || anchor.width == 0) {
            if (toolsHintTries++ < 20) b.root.post { showToolsHintOnce(b) } else toolsHintTries = 0
            return
        }
        toolsHintTries = 0
        val hint = b.toolsHint
        hint.visibility = View.VISIBLE
        hint.measure(
            View.MeasureSpec.makeMeasureSpec(hostW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val w = hint.measuredWidth
        val margin = dp(8)
        // 居中挂在按钮下方，贴边夹回来；三角始终指着按钮中心
        val center = anchor.left + anchor.width / 2
        val place = HintGeometry.place(
            hostWidth = hostW,
            anchorCenter = center,
            bubbleWidth = w,
            rowBottom = b.actionRow.bottom,
            margin = margin,
            caretWidth = dp(10),
            gap = dp(2)
        )
        hint.translationX = place.bubbleX.toFloat()
        hint.translationY = place.bubbleY.toFloat()
        b.toolsHintCaret.translationX = place.caretX.toFloat()
        Prefs.toolsHintSeen = true
        Diag.d("tools hint x=${place.bubbleX} y=${place.bubbleY} w=$w h=${hint.measuredHeight}")
        handler.postDelayed({ hideToolsHint(b) }, 6000)
    }

    private fun hideToolsHint(b: ViewKeyboardBinding) {
        if (b.toolsHint.visibility != View.VISIBLE) return
        b.toolsHint.visibility = View.GONE
    }

    // region 编辑工具面板（视图在 EditToolsPanel）

    private val editTools by lazy { EditToolsPanel(this, editToolsHost) }

    private val editToolsHost = object : EditToolsPanel.Host {
        override val palette: SkinPalette get() = pal
        override fun dp(v: Int) = this@AiImeService.dp(v)
        override fun string(id: Int, vararg args: Any) = getString(id, *args)
        override fun text(text: String, color: Int, sizeSp: Float) = panelText(text, color, sizeSp)
        override fun content() = binding?.panelContent
        override fun openFit(title: String) {
            binding?.let { openPanel(it, title, fitContent = true) }
        }
        override fun panelVisible() = binding?.panel?.visibility == View.VISIBLE
        override fun close() = closePanel()
        override fun tapFeedback(v: View) = this@AiImeService.tapFeedback(v)
        override fun selectedText() = hostSelectedText()
        override fun openAsk(question: String) = openAskPanel(question)
        override fun askAi() = showAskAi()
        override fun selectAll() = selectAllText()
        override fun copy() = copySelection()
        override fun paste() = pasteFromClipboard()
        override fun clear() = clearAllText()
        override fun moveCursor(steps: Int) = this@AiImeService.moveCursor(steps)
        override fun canUndo() = canUndoNow()
        override fun undo() = undoLastCommit()
        override fun rewrite(instruction: String) = aiRewrite(instruction)
        override fun hasConnection() = currentInputConnection != null
    }

    /** 编辑工具栏：问 AI / 全选 / 复制 / 粘贴 / 清空 */
    private fun showEditTools() = editTools.show()

    // endregion

    /**
     * 剪贴板面板：最近复制的内容按时间倒序排列。
     *
     * 点击直接粘贴到输入框，长按弹菜单（置顶 / 删除）。
     * 和编辑工具面板一样，粘贴前要先关面板——面板显示期间输入法失焦，
     * commitText 会打到空气上。
     */
    // region 剪贴板面板（列表在 ClipboardPanel）

    private val clip by lazy { ClipboardPanel(this, clipHost) }

    private val clipHost = object : ClipboardPanel.Host {
        override val palette: SkinPalette get() = pal
        override fun dp(v: Int): Int = this@AiImeService.dp(v)
        override fun string(id: Int, vararg args: Any): String =
            if (args.isEmpty()) getString(id) else getString(id, *args)
        override fun text(text: String, color: Int, sizeSp: Float): TextView =
            panelText(text, color, sizeSp)
        override fun content(): LinearLayout? = binding?.panelContent
        override fun open(title: String) {
            binding?.let { openPanel(it, title) }
        }
        override fun close() = closePanel()
        override fun tapFeedback(v: View) = this@AiImeService.tapFeedback(v)
        override fun toast(text: String) = this@AiImeService.toast(text)
        override fun pasteAfterClose(text: String) {
            closePanel()
            handler.postDelayed({
                currentInputConnection?.commitText(text, 1)
                toast(getString(R.string.clip_pasted))
            }, 350)
        }
        override fun choices(title: String, subtitle: String, items: List<Pair<String, () -> Unit>>) =
            showPanelDialog(title, subtitle, items)
        override fun refreshClipboard() = ClipHistory.refreshCurrent(this@AiImeService)
    }

    private fun showClipPanel() = clip.show()

    // endregion

    /**
     * 问一下 AI：拿输入框里已经写好的内容当问题。
     *
     * 为什么不用弹窗里的输入框：那是输入法自己开的窗口，IME 的输入连接
     * 很可能还挂在原应用上——用户对着手机说话，文字落进原输入框，
     * 弹窗里却还是空的，AI 自然收不到问题。
     * 改成读当前输入框，语音、打字两条路都天然可用，键盘也不会被挤走。
     *
     * 有选中文字就用选中的，否则用整段。
     */
    /** 宿主输入框里当前选中的文字；没有选区（或拿不到）就是空串 */
    private fun hostSelectedText(): String {
        val ic = currentInputConnection ?: return ""
        val et = runCatching {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull() ?: return ""
        val full = et.text?.toString().orEmpty()
        val start = et.selectionStart
        val end = et.selectionEnd
        return if (start in 0 until end && end <= full.length) full.substring(start, end) else ""
    }

    private fun showAskAi() {
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) {
            toast(getString(R.string.voice_need_provider))
            return
        }
        val ic = currentInputConnection
        if (ic == null) {
            toast(getString(R.string.ask_ai_need_text))
            return
        }
        val et = runCatching {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull()
        val full = et?.text?.toString().orEmpty()
        val selected = hostSelectedText()
        val question = selected.trim().ifBlank { full.trim() }
        if (question.isBlank()) {
            toast(getString(R.string.ask_ai_need_text))
            return
        }
        Diag.d("askAi: question len=${question.length}, selected=${selected.isNotBlank()}")
        askStream.show(question, provider)
    }

    // region 问一下 AI 的流式回答面板（视图在 AskStreamPanel）

    private val askStream by lazy { AskStreamPanel(askStreamHost, scope) }

    private val askStreamHost = object : AskStreamPanel.Host {
        override val palette: SkinPalette get() = pal
        override fun context() = this@AiImeService
        override fun dp(v: Int) = this@AiImeService.dp(v)
        override fun string(id: Int, vararg args: Any) =
            if (args.isEmpty()) getString(id) else getString(id, *args)
        override fun color(id: Int) = ContextCompat.getColor(this@AiImeService, id)
        override fun toast(text: String) = this@AiImeService.toast(text)
        override fun text(text: String, color: Int, sizeSp: Float) = panelText(text, color, sizeSp)
        override fun open(title: String) {
            binding?.let { openPanel(it, title) }
        }
        override fun content() = binding?.panelContent
        override fun close() = closePanel()
        override fun button(label: String, onClick: () -> Unit) = toolButton(label, onClick)
        override fun miniButton(label: String, onClick: () -> Unit) =
            hwButton(label, onClick = onClick).apply {
                layoutParams = LinearLayout.LayoutParams(dp(72), dp(32)).apply {
                    marginStart = dp(6)
                }
            }
        override fun attachedImage() = askImage.url
        override fun clearImage(silent: Boolean) = clearAskImage(silent)
        override fun startImagePick() = startAskImagePick(false)
        override fun insertAnswer(question: String, answer: String) {
            closePanel()
            handler.postDelayed({
                if (!replaceIfIntact(question, answer)) {
                    currentInputConnection?.commitText(answer, 1)
                }
            }, 350)
        }
        override fun post(block: () -> Unit) {
            handler.post(block)
        }
        override fun postScroll(block: () -> Unit) {
            binding?.panelScroll?.post(block) ?: handler.post(block)
        }
        override fun scrollTo(y: Int) {
            binding?.panelScroll?.scrollTo(0, y)
        }
        override fun contentHeight() = binding?.panelContent?.height ?: 0
        override fun scrollHeight() = binding?.panelScroll?.height ?: 0
    }

    // endregion

    /**
     * 若输入框末尾仍是 [original]，把它整段换成 [replacement]。
     * 用户已经动过那段文字就放弃，返回 false 交给调用方决定怎么处理。
     * 判定与写入都在 [TextOps.replaceIfIntact]。
     */
    private fun replaceIfIntact(original: String, replacement: String): Boolean =
        ops.replaceIfIntact(original, replacement)

    // region 面板抽屉

    /**
     * 键盘内面板版的「对话框」：标题 + 说明文字 + 一行操作按钮。
     * 实现在 [ImePanel.dialog]。
     */
    private fun showPanelDialog(
        title: String,
        message: String?,
        actions: List<Pair<String, () -> Unit>>
    ) = panel.dialog(title, message, actions)

    private val panel: ImePanel by lazy { ImePanel(panelHost) }

    private val panelHost: ImePanel.Host = object : ImePanel.Host {
        override fun context() = this@AiImeService
        override fun binding() = this@AiImeService.binding
        override fun dp(v: Int) = this@AiImeService.dp(v)
        override fun beforeOpen() {
            if (askMode) closeAskPanel()
        }

        override fun accent() = pal.accent
        override fun onSurface() = pal.onSurface
        override fun button(label: String, onClick: () -> Unit) =
            toolButton(label, onClick)
    }

    // endregion

    /** 候选网格入口（候选栏右侧的 ⌄），视图与翻页在 [CandidateGrid] */
    private fun showCandidateGrid() = grid.show()

    private val grid: CandidateGrid by lazy { CandidateGrid(gridHost, handler) }

    private val gridHost: CandidateGrid.Host = object : CandidateGrid.Host {
        override fun context() = this@AiImeService
        override fun binding() = this@AiImeService.binding
        override fun dp(v: Int) = this@AiImeService.dp(v)
        override fun string(id: Int) = getString(id)
        override fun color(id: Int) = ContextCompat.getColor(this@AiImeService, id)
        override fun muted() = pal.muted
        override fun onSurface() = pal.onSurface
        override fun openPanel(title: String) {
            this@AiImeService.binding?.let { openPanel(it, title) }
        }

        override fun closePanel() = this@AiImeService.closePanel()
        override fun text(text: String, color: Int, sizeSp: Float) =
            panelText(text, color, sizeSp)

        override fun button(label: String, onClick: () -> Unit) = toolButton(label, onClick)
        override fun tapFeedback(v: View) = this@AiImeService.tapFeedback(v)
        override fun order(list: List<RimeEngine.Candidate>, code: String) =
            orderCandidates(list, code)

        override fun commit(text: String) = this@AiImeService.commit(text)
        override fun refreshCandidates() = this@AiImeService.refreshCandidates()
        override fun rememberPick(code: String, word: String) =
            this@AiImeService.rememberPick(code, word)
    }
    private fun toolButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(pal.onSurface)
        background = SkinDrawables.key(pal)
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginStart = dp(4)
            marginEnd = dp(4)
        }
        setOnClickListener {
            tapFeedback(it)
            onClick()
        }
    }

    /**
     * AI 改写：有选中就改选中部分，没选中就改整段。
     * 选中状态下 commitText 会自动替换选区，不用手动删。
     */
    private fun aiRewrite(instruction: String) {
        val ic = currentInputConnection ?: return
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) {
            toast(getString(R.string.voice_need_provider))
            return
        }
        val et = runCatching {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull() ?: return
        val full = et.text?.toString().orEmpty()
        if (full.isBlank()) return
        val st = et.selectionStart
        val en = et.selectionEnd
        val hasSelection = st in 0 until en && en <= full.length
        val target = if (hasSelection) full.substring(st, en) else full

        scope.launch {
            val result = runCatching {
                ReplyEngine.rewrite(provider, target, instruction)
            }.getOrNull()
            Diag.d("ai rewrite result: \"${result?.take(60)}\"")
            if (result.isNullOrBlank()) {
                toast(getString(R.string.voice_failed))
                return@launch
            }
            runCatching {
                ic.beginBatchEdit()
                if (!hasSelection) {
                    // 整段替换：先全选再提交
                    ic.setSelection(0, full.length)
                }
                ic.commitText(result, 1)
                ic.endBatchEdit()
                // 面板挡着正文，不给个回执用户以为没反应
                toast(getString(R.string.tools_rewritten))
            }.onFailure { Diag.e("ai rewrite apply failed", it) }
        }
    }

    // region 文本操作

    private val ops by lazy { TextOps(opsHost) }

    private val opsHost: TextOps.Host = object : TextOps.Host {
        override fun connection() = currentInputConnection
        override fun context() = this@AiImeService
        override fun string(id: Int) = getString(id)
        override fun toast(text: String) = this@AiImeService.toast(text)
    }

    private fun selectAllText() = ops.selectAll()

    private fun copySelection() = ops.copy()

    private fun pasteFromClipboard() = ops.paste()

    // endregion


    private fun showSchemaPanel() {
        val b = binding ?: return
        openPanel(b, getString(R.string.schema_panel_title))
        val list = RimeEngine.schemas()
        if (list.isEmpty()) {
            b.panelContent.addView(panelText(getString(R.string.schema_panel_empty), pal.muted, 12f))
            return
        }
        val current = RimeEngine.currentSchema()
        list.forEach { (id, name) ->
            val active = id == current
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                isClickable = true
                setOnClickListener { selectSchemaFromPanel(id, name) }
            }
            row.addView(TextView(this).apply {
                text = name
                textSize = 13.5f
                setTextColor(
                    if (active) pal.accent else pal.onSurface
                )
            })
            row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            row.addView(TextView(this).apply {
                text = if (active) "✓" else ""
                textSize = 12f
                setTextColor(pal.accent)
            })
            b.panelContent.addView(row)
        }
        // 面板里只有方案名，用户不知道「9 键」会连带换布局 —— 说一句，省得以为点错了
        b.panelContent.addView(panelText(getString(R.string.schema_panel_hint), pal.muted, 11f).apply {
            setPadding(0, dp(12), 0, dp(4))
        })
    }

    /**
     * 方案面板/调试入口共用的切换逻辑。
     *
     * 9键/9键五笔不只是 Rime 方案，还是键盘布局：只 selectSchema 的话
     * 内存里的 layout 还是 QWERTY，键盘照旧画微软双拼，用户看到的就是
     * 「提示已切换到9键，但键盘没变」。
     */
    private fun selectSchemaFromPanel(id: String, name: String) {
        val previous = RimeEngine.currentSchema()
        val wantLayout = when {
            id == "t9_pinyin" -> Prefs.LAYOUT_T9
            id == "t9_wubi" -> Prefs.LAYOUT_T9_WUBI
            else -> Prefs.LAYOUT_QWERTY
        }
        if (wantLayout != Prefs.LAYOUT_QWERTY && !previous.startsWith("t9")) {
            Prefs.schemaBeforeT9 = previous
        }
        Prefs.keyboardLayout = wantLayout
        RimeEngine.selectSchema(id)
        layout = wantLayout
        closePanel()
        renderKeyboard()
        refreshCandidates()
        toast(getString(R.string.schema_switched, name))
    }

    // endregion

    // region 模式切换

    private fun toggleKeyboard() {
        keyboardVisible = !keyboardVisible
        updateMode()
    }

    private fun updateMode() {
        val b = binding ?: return
        b.keyboardPane.visibility = if (keyboardVisible) View.VISIBLE else View.GONE
        b.suggestHeader.visibility = if (keyboardVisible) View.GONE else View.VISIBLE
        b.suggestList.visibility = if (keyboardVisible) View.GONE else View.VISIBLE
        syncModeButton(b)
        Diag.d("updateMode keyboardVisible=$keyboardVisible page=$page h=${b.root.height}")
        if (keyboardVisible) renderKeyboard()
        refreshCandidates()
    }

    /**
     * 状态栏右侧那个模式按钮，内容随模式走：
     * 键盘模式下是「生成回复」——AI 入口；
     * 建议列表模式下是「切回键盘」——纯出口。
     * 两种状态都只有文字，不加背景/描边。
     */
    private fun syncModeButton(b: ViewKeyboardBinding) {
        val ai = keyboardVisible
        b.btnKeyboard.text = getString(
            if (ai) R.string.kb_mode_suggest else R.string.kb_mode_keys
        )
        b.btnKeyboard.background = null
    }

    // endregion

    // region 顶部状态

    private fun onContextChanged(ctx: ScreenContext?) {
        updateContextBar()
        if (secureInput) return
        if (!isVisible || ctx == null || cards.generating) return
        if (!Prefs.autoSuggest) return
        // 首次授权询问还开着：先让用户把话看完，别被自动生成抢了层
        if (access.promptPending) return
        if (ctx.signature == cards.lastSignature) return
        handler.postDelayed({
            val latest = ScreenContextStore.current
            if (latest != null && latest.signature == ctx.signature) generate(manual = false)
        }, 450)
    }


    private fun accessibilityOn(): Boolean = access.connected()

    private fun updateContextBar() = rail.updateContext()

    private fun updateAccountBar() = rail.updateAccount()

    private fun refreshAccountQuietly() = rail.refreshAccount()


    /** 没开无障碍时，点状态栏先去开权限；开了才展开已读内容 */
    private fun openContextOrAccessibility() {
        if (!accessibilityOn() && ScreenContextStore.current == null) {
            openAccessibilitySettings()
            return
        }
        // 读取开关被关掉时，点一下直接去「上下文」分区把它打开，别只干等
        if (!Prefs.captureEnabled) {
            openSettings(scrollTo = SETTINGS_ANCHOR_CONTEXT)
            return
        }
        // 截图能力缺失只能靠用户重新开一次无障碍开关，跳过去最快
        if (ScreenContextStore.screenshotBlocked && ScreenContextStore.current == null) {
            openAccessibilitySettings()
            return
        }
        showContextPanel()
    }


    private fun promptScreenAccess(onProceed: (() -> Unit)? = null) = access.prompt(onProceed)

    private fun maybePromptAccessFirstRun(): Boolean = access.promptFirstRun()

    private fun notifyAccessEnabled() = access.notifyIfJustEnabled()

    private fun openAccessibilitySettings() = access.openSettingsPage()

    private val access: AccessGate by lazy { AccessGate(accessHost) }

    private val accessHost: AccessGate.Host = object : AccessGate.Host {
        override fun context() = this@AiImeService
        override fun string(id: Int, vararg args: Any): String = getString(id, *args)
        override fun visible() = isVisible
        override fun hasBinding() = binding != null
        override fun post(delayMs: Long, block: () -> Unit) {
            handler.postDelayed({ block() }, delayMs)
        }
        override fun dialog(
            title: String,
            message: String?,
            actions: List<Pair<String, () -> Unit>>
        ) = showPanelDialog(title, message, actions)
        override fun closePanel() = this@AiImeService.closePanel()
        override fun toast(text: String) = this@AiImeService.toast(text)
        // 不能转调 openAccessibilitySettings()：那条薄包装正是转给本对象的，会绕成死循环
        override fun openSettingsPage() {
            if (!ScreenReaderService.openSettings(this@AiImeService)) {
                toast(getString(R.string.acc_guide_title))
            }
        }
    }

    private val rail: StatusRail by lazy { StatusRail(railHost) }

    private val railHost: StatusRail.Host = object : StatusRail.Host {
        override fun binding() = this@AiImeService.binding
        override fun context() = this@AiImeService
        override fun string(id: Int, vararg args: Any): String = getString(id, *args)
        override fun muted() = pal.muted
        override fun connected() = access.connected()
        // secureInput 在 companion 里，不能走 this@AiImeService
        override fun secureInput() = AiImeService.secureInput
        override fun openAccessibility() = openAccessibilitySettings()
        override fun scope() = this@AiImeService.scope
        override fun handwritingProvider() = handwritingVisionProvider()
    }

    private fun showContextPanel() {
        val b = binding ?: return
        val ctx = ScreenContextStore.current
        openPanel(b, getString(R.string.kb_context_title))
        if (ctx == null) {
            val blocked = ScreenContextStore.lastEmptyLabel
            when {
                !accessibilityOn() -> b.panelContent.addView(
                    panelText(getString(R.string.kb_context_no_acc), pal.accent, 12.5f).apply {
                        setPadding(0, dp(4), 0, dp(8))
                        setOnClickListener { openAccessibilitySettings() }
                    }
                )
                !Prefs.captureEnabled -> b.panelContent.addView(
                    panelText(getString(R.string.kb_context_capture_off), pal.accent, 12.5f).apply {
                        setPadding(0, dp(4), 0, dp(8))
                        setOnClickListener { openSettings(scrollTo = SETTINGS_ANCHOR_CONTEXT) }
                    }
                )
                // 截图能力缺失：让用户重新开一次无障碍开关
                ScreenContextStore.screenshotBlocked -> b.panelContent.addView(
                    panelText(getString(R.string.kb_context_recap), pal.accent, 12.5f).apply {
                        setPadding(0, dp(4), 0, dp(8))
                        setOnClickListener { openAccessibilitySettings() }
                    }
                )
                // 应用屏蔽了读屏：说清原因和退路，别让用户以为是「还没读到」
                blocked != null -> b.panelContent.addView(
                    panelText(getString(R.string.kb_context_blocked, blocked), pal.onSurface, 12.5f)
                )
                else -> b.panelContent.addView(
                    panelText(getString(R.string.kb_context_idle), pal.muted, 12f)
                )
            }
            b.panelContent.addView(
                panelText(getString(R.string.kb_context_note), pal.muted, 11f)
                    .apply { setPadding(0, dp(12), 0, 0) }
            )
            return
        }
        b.panelContent.addView(
            panelText(
                getString(R.string.kb_context_meta, ctx.appLabel, ctx.lines.size, ctx.packageName),
                pal.muted, 11f
            )
                .apply { setPadding(0, 0, 0, dp(6)) }
        )
        ctx.lines.forEach { line ->
            b.panelContent.addView(
                panelText(line, pal.onSurface, 12.5f)
                    .apply { setPadding(0, dp(5), 0, dp(5)) }
            )
        }
        b.panelContent.addView(
            panelText(getString(R.string.kb_context_note), pal.muted, 11f)
                .apply { setPadding(0, dp(12), 0, 0) }
        )
    }

    private fun showAccountPanel() {
        val b = binding ?: return
        openPanel(b, getString(R.string.account_section))
        val providers = Prefs.providers()
        if (providers.isEmpty()) {
            b.panelContent.addView(panelText(getString(R.string.account_empty), pal.muted, 12f))
            return
        }
        providers.forEach { provider ->
            val active = provider.id == Prefs.activeId()
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(11), 0, dp(11))
                isClickable = true
                setOnClickListener {
                    Prefs.setActiveId(provider.id)
                    cards.reset()
                    closePanel()
                    updateAccountBar()
                    refreshAccountQuietly()
                    // 三种情况要说三种话：没填 Key、填了但读不到聊天内容、都就绪。
                    // 原来一律甩「还没有可用的模型」，模型配好了的人会一头雾水。
                    when {
                        !provider.ready -> {
                            showPlaceholder(getString(R.string.kb_need_provider))
                            toast(getString(R.string.account_pending_toast, provider.name))
                        }
                        ScreenContextStore.current == null -> {
                            showPlaceholder(rail.placeholderHint(), rail.hintAction())
                        }
                        else -> generate(manual = true)
                    }
                }
            }
            row.addView(TextView(this).apply {
                text = provider.name
                textSize = 13.5f
                setTextColor(pal.onSurface)
            })
            row.addView(TextView(this).apply {
                text = provider.type.label
                textSize = 10f
                setTextColor(pal.muted)
                setPadding(dp(8), 0, 0, 0)
            })
            row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            row.addView(TextView(this).apply {
                text = when {
                    active -> "✓ ${getString(R.string.account_active)}"
                    !provider.ready -> getString(R.string.account_pending)
                    else -> ""
                }
                textSize = 11f
                setTextColor(if (active) pal.success else pal.muted)
            })
            b.panelContent.addView(row)
            b.panelContent.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
                setBackgroundColor(pal.stroke)
            })
        }
        b.panelContent.addView(panelText(getString(R.string.account_manage), pal.accent, 12.5f).apply {
            setPadding(0, dp(14), 0, dp(10))
            isClickable = true
            setOnClickListener {
                closePanel()
                // 从「AI 账号」过来是去配模型的，直接落到「模型服务」区块，别让用户从顶部找
                openSettings(SETTINGS_ANCHOR_MODEL)
            }
        })
    }

    /**
     * 打开内嵌面板（开关、高度模式、淡出都在 [ImePanel]）。
     *
     * 保留 [b] 参数只为兼容调用点：面板始终作用于当前 binding。
     */
    private fun openPanel(b: ViewKeyboardBinding, title: String, fitContent: Boolean = false) =
        panel.open(title, fitContent)

    private fun closePanel() = panel.close()

    private fun panelText(text: String, color: Int, size: Float): TextView =
        panel.text(text, color, size)

    // region 版本更新
    // region 版本更新

    private val update by lazy {
        UpdateBar(
            binding = { binding },
            scope = scope,
            string = { id, args -> getString(id, *args) },
            accent = { pal.accent },
            startActivity = { runCatching { startActivity(it) } },
            hideSelf = { requestHideSelf(0) }
        )
    }

    private fun maybeCheckUpdate(b: ViewKeyboardBinding) = update.maybeCheck()

    private fun openUpdatePage() = update.openPage(this)

    // endregion

    private fun openSettings(scrollTo: String = "") {
        val intent = Intent(this, SettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (scrollTo.isNotBlank()) intent.putExtra(EXTRA_SETTINGS_SCROLL_TO, scrollTo)
        startActivity(intent)
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    // endregion
}
