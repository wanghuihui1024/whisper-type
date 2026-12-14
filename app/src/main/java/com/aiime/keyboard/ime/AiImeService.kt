package com.aiime.keyboard.ime

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.Base64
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
import com.aiime.keyboard.ai.AsrClient
import com.aiime.keyboard.ai.BaiduOcr
import com.aiime.keyboard.ai.ReplyEngine
import com.aiime.keyboard.ai.VoiceRecorder
import com.aiime.keyboard.ai.ZhipuVisionOcr
import com.aiime.keyboard.context.ScreenContext
import com.aiime.keyboard.context.ScreenContextStore
import com.aiime.keyboard.context.ScreenReaderService
import com.aiime.keyboard.data.CandidateMemory
import com.aiime.keyboard.data.PredictMemory
import com.aiime.keyboard.data.ClipHistory
import com.aiime.keyboard.data.ClipItem
import com.aiime.keyboard.data.Phrase
import com.aiime.keyboard.data.PhraseStore
import com.aiime.keyboard.data.Provider
import com.aiime.keyboard.data.ProviderType
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.Updater
import com.aiime.keyboard.databinding.ViewKeyboardBinding
import com.aiime.keyboard.ui.HandwritingView
import com.aiime.keyboard.theme.GlassStyle
import com.aiime.keyboard.theme.SkinDrawables
import com.aiime.keyboard.theme.SkinManager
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 「问一下 AI」的系统提示。多轮提醒必须写在这里：
 * 历史消息只是「上文」，不明确要求模型用它，追问照样会被当成全新问题答。
 */
private const val ASK_SYSTEM =
    "你是中文助手，回答简洁明确，不要客套话。" +
        "这是多轮对话：结合上文理解省略和指代（如「他」「那个」「这首歌」），" +
        "上文没有的信息不要编造；与上文无关的新问题正常回答即可。"

class AiImeService : InputMethodService() {

    companion object {
        @Volatile
        var instance: AiImeService? = null

        /** 候选格类型：普通拼音候选 / 上屏后的联想 / 自定义短语 */
        private const val CHIP_CANDIDATE = 0
        private const val CHIP_PREDICT = 1
        private const val CHIP_PHRASE = 2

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

        /** 状态栏模型行每帧停留时长：短于 3 秒读者跟不上，长于 5 秒轮一圈要等太久 */
        private const val MODEL_FRAME_MS = 3500L

        /** 连点 ⇧ 判锁定的窗口：再长会把「按错了又按一次」也当成锁定 */
        private const val SHIFT_DOUBLE_TAP_MS = 320L

        /** 符号页数量（不含表情页）：翻页键上直接显示 x/5 */
        private const val SYMBOL_PAGE_COUNT = 5

        /**
         * 语音转写标点修正的提示词。
         * 核心约束是「只动标点、不动文字」，否则 delete+rewrite 会破坏用户内容。
         */
        private val PUNCT_SYSTEM_PROMPT = """
            你是中文标点修正器。用户给你一段语音转写的文字，你只做一件事：整理标点。
            规则：
            1. 在自然断句处补上逗号、句号、问号、感叹号、顿号、分号、冒号
            2. 修正明显用错的标点，删除重复多余的标点
            3. 句末必须有句号、问号或感叹号之一
            4. 绝对不要改动文字本身：不增字、不删字、不改字、不换同义词
            5. 不要添加引号、括号、书名号这类需要成对判断的符号
            6. 直接输出整理后的文字，不要任何解释、不要重复原文
        """.trimIndent()

        /**
         * 语音纠错候选的提示词：比标点修正多一步「同音错字」。
         * 语音识别容易把字听错（说「逗号」识别成「导航」），让模型结合上下文判断。
         */
        private val VOICE_FIX_PROMPT = """
            你是中文语音输入的校正器。输入是一段语音识别出来的文字，可能有同音错字、错别字和缺失的标点。
            你要做三件事：
            1. 补全标点，句末必须有句号、问号或感叹号
            2. 结合上下文改正明显的同音错字/错别字（例如把「导航」改成「逗号」这类被听错的词）
            3. 删掉「嗯、啊、呃」这类没有意义的口头禅
            约束：
            - 拿不准的地方原样保留，绝不为了通顺而改写句子、换同义词、增删信息
            - 只输出校正后的文字本身：不要解释、不要引号、不要额外换行
        """.trimIndent()
    }

    private var binding: ViewKeyboardBinding? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())

    /** 当前面板是否「高度贴内容」模式（工具面板用），见 [openPanel] */
    private var panelFitsContent = false

    /**
     * 状态栏第二行的轮播帧号。三个功能各用各的模型（AI / 语音 / 手写），
     * 一行装不下，就按 [MODEL_FRAME_MS] 逐帧轮。
     */
    private var modelFrame = 0

    private val modelTick = object : Runnable {
        override fun run() {
            if (!isVisible) return
            modelFrame++
            updateAccountBar()
            handler.postDelayed(this, MODEL_FRAME_MS)
        }
    }

    /** 键盘内更新检查：12 小时最多发一次请求，与主界面共用同一条时间戳 */
    private var updateChecking = false

    private var page: Page = Page.LETTERS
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

    private var generating = false
    private var lastSuggestedSignature: String? = null
    private var suggestions: List<String> = emptyList()

    /** 上屏后的联想候选（由 PredictEngine 提供），与拼音候选是两套东西 */
    private var predictList: List<String> = emptyList()

    /** 上屏学习：最近一次有效上屏的词，作为下一次上屏的前文 */
    private var lastCommittedWord: String? = null

    /** 两次上屏之间敲过空格：学到的联想词要带上这个空格 */
    private var spaceBeforeNext = false

    /** 左下角是否正显示分号（组合态）；只换这个键的文字，不再重建整块键盘 */
    private var semiSlotActive = false

    /** 左下角那颗「⇧ / ;」键的视图引用 */
    private var semiSlotView: TextView? = null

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

    private var hwPane: android.widget.FrameLayout? = null
    private var hwView: HandwritingView? = null
    private var hwRecognizing = false
    private var hwButton: TextView? = null
    private var askPane: android.widget.FrameLayout? = null
    private var askInput: android.widget.EditText? = null
    /** 面板顶部「已记住前 N 轮 · 点此新对话」提示行，无记忆时隐藏 */
    private var askCtxView: TextView? = null
    /** 面板版回答区：外框（限高可滚动）+ 文字。裸 TextView 会随内容无限长把键盘撑出屏幕 */
    private var askAnswerBox: android.widget.ScrollView? = null
    private var askAnswerView: TextView? = null
    private var askInsertRow: LinearLayout? = null
    /** 面板版思考过程：外框（限高可滚动）+ 文字 */
    private var askPanelThinkBox: android.widget.ScrollView? = null
    private var askPanelThink: TextView? = null
    private var askPanelThinkExpanded = false
    /** 本轮附图（base64 data URL）。只活内存里：发完/收起就清，不写记忆 */
    private var askAttachedImage: String? = null
    private var askImageButton: TextView? = null
    private var askImagePreviewRow: LinearLayout? = null
    private var askImagePreview: android.widget.ImageView? = null
    /** 图片按钮归属：true=键盘内提问面板，false=宿主输入框那套流式面板 */
    private var askImageTargetPanel = true
    /** 流式面板的当前问题/账号：相册回来后要按同样的参数重发一次 */
    private var askStreamQuestion = ""
    private var askStreamProvider: Provider? = null
    private var askStreamImageButton: TextView? = null
    /** 去相册前先存下未发的问题，回来重建面板时还原 */
    private var askPendingDraft: String? = null
    /** 相册返回后输入视图可能已重建，等 onStartInputView 再恢复一次 */
    private var askRestorePending = false
    private val askBuffer = StringBuilder()
    private var askAnswerText: String = ""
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
    private var candidateBar: LinearLayout? = null
    private var preeditView: TextView? = null
    private var candidateRow: LinearLayout? = null
    private var pageRow: LinearLayout? = null
    private var prevPageBtn: TextView? = null
    private var nextPageBtn: TextView? = null

    /** 候选栏右侧的「展开为网格」按钮 */
    private var gridBtnRef: TextView? = null
    private var candidateScroll: android.widget.HorizontalScrollView? = null

    /**
     * 状态区（提示行 + 模型行）与候选栏的叠层容器。
     * 两层用 alpha 切换，全程不动 visibility / 高度 / layoutParams，见 [SwapHost]。
     */
    private var swapHost: SwapHost? = null

    /** 候选栏是否正占着「提示行 + 模型行」的位置（见 applyBarSwap） */
    private var barSwapActive = false

    /** 最近一次上屏内容与时间，用于撤销 */
    private var undoText: String? = null
    private var undoAt = 0L

    /** 引导气泡等布局宽度的重试次数，见 showToolsHintOnce */
    private var toolsHintTries = 0

    private enum class Page { LETTERS, SYMBOLS, SYMBOLS2, SYMBOLS3, SYMBOLS4, SYMBOLS5, EMOJI }

    private sealed interface KeyAction {
        data class Text(val value: String) : KeyAction
        data object Shift : KeyAction
        data object Delete : KeyAction
        data object Enter : KeyAction
        data object Space : KeyAction
        data object ToSymbols : KeyAction
        data object ToLetters : KeyAction
        /** 表情页直达：以前要从符号页连点四次 » 才翻得到 */
        data object ToEmoji : KeyAction
        /** 符号页之间循环切换 */
        data object NextSymbol : KeyAction
        data object ToggleChinese : KeyAction
        /** 占位：把整行往右推，模拟电脑键盘的阶梯错位 */
        data object Spacer : KeyAction
    }

    private data class KeySpec(
        val label: String,
        val weight: Float = 1f,
        val action: KeyAction,
        val accent: Boolean = false,
        val highlight: Boolean = false,
        val textSize: Float = 21f
    )

    private data class RowSpec(val keys: List<KeySpec>, val paddingDp: Int = 0)

    /** 键盘行高 / 候选行高，集中在这里调，改大小只动这两处 */
    private val keyRowHeightDp = 42
    private val candidateRowHeightDp = 32

    /**
     * 字符键（字母 / 数字 / 标点 / 表情）统一字号。
     *
     * 42dp 的键高原本配 21sp，字母几乎把键面撑满，行与行挤成一片黑；
     * 收到 18sp 后上下各留出 3dp 呼吸位，整块键面的观感清爽很多，
     * 单手盲打时字母轮廓依然清晰。数字页、符号页一起跟着走，翻页时字重才不会忽大忽小。
     */
    private val KEY_LABEL_SIZE = 18f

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
            if (panelFitsContent) return@addOnLayoutChangeListener
            val target = v.height - v.paddingTop - v.paddingBottom
            if (target > 0 && b.panelContent.minimumHeight != target) {
                b.panelContent.minimumHeight = target
            }
        }
        b.btnKeyboard.setOnClickListener { toggleKeyboard() }
        b.btnHide.setOnClickListener { requestHideSelf(0) }
        b.btnVoice.setOnClickListener { toggleVoiceInput() }
        hwButton = b.btnHandwriting
        b.btnHandwriting.setOnClickListener { toggleHandwriting() }
        updateHandwritingButton(false)
        setupVoiceHoldGesture(b)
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
        setupHandwritingPanel(b)
        setupAskPanel(b)
        renderKeyboard()
        updateMode()
        showPlaceholder(contextPlaceholderHint(), contextHintAction())
        RimeEngine.prepareAsync(this) { ok ->
            Diag.d("rime prepare done ok=$ok")
            if (ok) flushPendingKeys()
            refreshCandidates()
        }
        Diag.d("onCreateInputView done")
        return b.root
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
        // 输入视图被重建过（换皮肤/换 App）时面板可能已经不在屏幕上，
        // 这时不能还认为文字要往面板里送，否则字会打进看不见的输入框。
        // 面板还在屏上的情况不动光标判定：交给 onUpdateSelection 判断宿主是否接管。
        if (askMode && askPane?.visibility != View.VISIBLE) {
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
        lastCommittedWord = null
        spaceBeforeNext = false
        layout = Prefs.keyboardLayout
        applyLayoutSchema()
        RimeEngine.prepareAsync(this) { ok -> if (ok) flushPendingKeys(); refreshCandidates() }
        ScreenContextStore.listener = { ctx -> onContextChanged(ctx) }
        ScreenContextStore.statusListener = {
            updateContextBar()
            // 建议模式下占位文案也是「读屏状态」的一部分，扫描结果变了要跟着换
            if (!keyboardVisible && !generating) {
                showPlaceholder(contextPlaceholderHint(), contextHintAction())
            }
        }
        semiSlotActive = false
        renderKeyboard()
        updateMode()
        updateContextBar()
        // 键盘刚弹出时无障碍事件多半已经发完了（切聊天页、点输入框都在键盘可见之前），
        // 不主动扫就只能等用户下一次打字，状态栏会一直挂着提示语。这里补两次：
        // 一次抢速度，一次等窗口/列表稳下来。
        ScreenReaderService.requestScan(180)
        ScreenReaderService.requestScan(650)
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
        modelFrame = 0
        updateAccountBar()
        handler.removeCallbacks(modelTick)
        handler.postDelayed(modelTick, MODEL_FRAME_MS)
        binding?.let { maybeCheckUpdate(it) }
        refreshAccountQuietly()
        notifyAccessEnabled()
        // 从相册选图回来时输入视图可能被重建，等它稳下来把提问面板恢复回去
        if (askRestorePending) {
            handler.postDelayed({
                if (!isVisible || !askRestorePending) return@postDelayed
                askRestorePending = false
                val draft = askPendingDraft ?: ""
                askPendingDraft = null
                openAskPanel(draft)
            }, 150)
        }
        // 首次使用先问一次无障碍授权，问完这轮不自动生成（面板挡着，生成了也看不见）
        if (maybePromptAccessFirstRun()) return
        if (Prefs.autoSuggest && !accPromptPending) {
            handler.postDelayed({ generate(manual = false) }, 700)
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        isVisible = false
        markOverlay(false)
        ScreenContextStore.keyboardTopY = 0
        ScreenContextStore.draftHint = ""
        // 离开输入框（例如退出聊天页）后联想必须失效，
        // 否则下次进来会看到上一条消息末尾词的下文联想
        predictList = emptyList()
        lastCommittedWord = null
        spaceBeforeNext = false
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
        handler.removeCallbacks(autoStopVoice)
        handler.removeCallbacks(voiceTick)
        voiceJob?.cancel()
        runCatching { deletePulse?.cancel() }
        deletePulse = null
        recorder.cancel()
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

    // region 语音输入（录音 + 云端 ASR，边说边出字）

    private val recorder = VoiceRecorder()
    private var recognizing = false
    private var voiceJob: Job? = null
    private val asrMutex = Mutex()

    /** 本轮录音已经上屏的字数，用于状态行反馈 */
    private var voiceChars = 0

    /** 本轮语音已上屏的原文，标点修正后要整段替换它 */
    private val voiceCommitted = StringBuilder()

    /** 语音状态提示文本；非空时占用候选栏编码行，优先于拼音/联想显示 */
    private var voiceStatus: String? = null
    private var voiceDots = 0

    /** 本轮语音识别最后一次失败原因；收尾时用它替换「没听清」，别让真原因被盖掉 */
    private var lastAsrError: String? = null

    /** 错误提示的展示截止时间；在此之前录音/识别状态不许覆盖状态行 */
    private var voiceErrorUntil = 0L

    /** 错误提示展示时长：占着候选栏太久会挡住打字，2 秒够读完原因 */
    private val VOICE_ERROR_SHOW_MS = 2_000L

    // region 语音：波形反馈 / 说完自动结束（对标微信输入法）

    /** 音量柱状图字符，从静音到最大 */
    private val VOICE_BARS = "▁▂▃▄▅▆▇█"

    /** 最近几帧音量，用来画一条滚动的波形 */
    private val levelHistory = ArrayDeque<Float>()

    /** 本轮是否已经开口说过话；没说过不自动结束，避免误触秒退 */
    private var voiceSpoke = false

    /** 静音起点；0 表示当前不是静音状态 */
    private var quietSince = 0L

    /** 当前是否处于「按住说话」手势中（松手即结束） */
    private var holdActive = false

    /** AI 纠错建议文本；非空时候选栏显示「用修正版 / 保留原文」供选择 */
    private var voiceFix: String? = null

    /** 说完停顿这么久就自动收尾上屏 */
    private val VOICE_END_SILENCE_MS = 2_200L

    // endregion

    /** 说话音量下限；实测本机归一化音量说话时约 2e-4 ~ 5e-3，阈值必须按这个量级设 */
    private val VOICE_SPEAK_LEVEL = 4e-4f

    /** 低于这个值算停顿 */
    private val VOICE_QUIET_LEVEL = 3e-4f

    private val voiceTick = object : Runnable {
        override fun run() {
            if (recorder.isRecording) {
                val now = System.currentTimeMillis()
                val lv = recorder.level
                if (lv > VOICE_SPEAK_LEVEL) {
                    voiceSpoke = true
                    quietSince = 0L
                }
                levelHistory.addLast(lv)
                while (levelHistory.size > 7) levelHistory.removeFirst()

                // 说完停顿即自动结束，省掉再点一次麦克风
                if (voiceSpoke && lv <= VOICE_QUIET_LEVEL) {
                    if (quietSince == 0L) quietSince = now
                    if (now - quietSince >= VOICE_END_SILENCE_MS) {
                        quietSince = 0L
                        finishVoiceInput()
                        return
                    }
                }

                // 报错提示的展示窗口内不刷录音状态，否则 ⚠ 行 200ms 就被冲掉，
                // 用户只看到「没听清」，真正的原因（余额不足等）根本看不到
                if (System.currentTimeMillis() >= voiceErrorUntil) {
                    val sec = (recorder.elapsedMs / 1000).toInt()
                    // 波形按 0~5e-3 映射到 8 档，适配本机的低音量量级
                    val wave = levelHistory.joinToString("") {
                        VOICE_BARS[(it / 5e-3f * 7f).toInt().coerceIn(0, 7)].toString()
                    }
                    voiceStatus = buildString {
                        append("%d:%02d ".format(sec / 60, sec % 60))
                        append(wave)
                        if (voiceChars > 0) append(" · 已上屏 $voiceChars 字")
                        else if (quietSince > 0) append(" · 停顿中")
                    }
                    applyVoiceStatus()
                }
                handler.postDelayed(this, 200)
            } else if (recognizing) {
                if (System.currentTimeMillis() >= voiceErrorUntil) {
                    voiceDots = (voiceDots + 1) % 4
                    voiceStatus = "正在识别" + ".".repeat(voiceDots)
                    applyVoiceStatus()
                }
                handler.postDelayed(this, 400)
            }
        }
    }

    /** 只刷新编码行，不重建候选，避免每 250ms 抖动 */
    private fun applyVoiceStatus() {
        val text = voiceStatus ?: return
        // 候选栏没建好（或键盘已收起）就别动，避免在无视图状态下切层
        candidateBar ?: return
        val preedit = preeditView ?: return
        if (!keyboardVisible) return
        applyBarSwap(true)
        preedit.visibility = View.VISIBLE
        preedit.text = text
    }

    // region AI 请求期间的进度提示

    /** 是否正在等 AI 回复 */
    private var askBusy = false

    /** 在编码行上跑「AI 正在思考···」，让几秒的等待有可见反馈 */
    private val askTick = object : Runnable {
        override fun run() {
            if (!askBusy) return
            voiceDots = (voiceDots + 1) % 4
            voiceStatus = "AI 正在思考" + ".".repeat(voiceDots)
            applyVoiceStatus()
            handler.postDelayed(this, 350)
        }
    }

    private fun setAskBusy(on: Boolean) {
        if (on) {
            askBusy = true
            voiceDots = 0
            handler.removeCallbacks(askTick)
            handler.post(askTick)
        } else {
            askBusy = false
            handler.removeCallbacks(askTick)
            clearVoiceStatus()
            refreshCandidates()
        }
    }

    // endregion

    private fun clearVoiceStatus() {
        handler.removeCallbacks(voiceTick)
        voiceStatus = null
    }

    private fun toggleVoiceInput() {
        if (recognizing) {
            toast(getString(R.string.voice_recognizing))
            return
        }
        if (recorder.isRecording) {
            finishVoiceInput()
            return
        }
        startVoiceInput()
    }

    /** 开始一轮语音输入；权限/服务未就绪时给出提示并返回 false */
    private fun startVoiceInput(): Boolean {
        if (recognizing || recorder.isRecording) return false
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            toast(getString(R.string.voice_need_permission))
            openAppSettings()
            return false
        }
        if (Prefs.activeProvider()?.ready != true) {
            toast(getString(R.string.voice_need_provider))
            // 账号都不可用：去「模型服务」区块补账号，语音区块里没有添加入口
            openSettings(scrollTo = SETTINGS_ANCHOR_MODEL)
            return false
        }
        // 账号能聊天 ≠ 能转写：DeepSeek / Kimi 这类只有文本模型，得先把语音模型配上
        if (Prefs.asrProvider() == null) {
            val who = Prefs.activeProvider()?.name.orEmpty()
            toast(getString(R.string.voice_need_asr_model, who))
            // 缺的是语音模型：落到「语音输入」区块，那有语音模型行 + 缺配提示
            openSettings(scrollTo = SETTINGS_ANCHOR_VOICE)
            return false
        }
        if (!recorder.start()) {
            toast(getString(R.string.voice_record_failed))
            return false
        }
        updateVoiceIcon()
        voiceChars = 0
        voiceFix = null
        voiceCommitted.setLength(0)
        voiceDots = 0
        voiceSpoke = false
        quietSince = 0L
        lastAsrError = null
        // 上一轮的失败提示窗口必须清掉，否则新录音前几秒被旧 voiceErrorUntil 压着不刷新
        voiceErrorUntil = 0L
        levelHistory.clear()
        handler.removeCallbacks(voiceTick)
        handler.post(voiceTick)
        handler.removeCallbacks(autoStopVoice)
        handler.postDelayed(autoStopVoice, 30_000)
        startChunkLoop()
        return true
    }

    /**
     * 麦克风「按住说话」：按住 180ms 进入对讲模式，松手即结束；
     * 短按仍走原来的点击切换（点击开始 → 点击结束），两种习惯都支持。
     */
    private fun setupVoiceHoldGesture(b: ViewKeyboardBinding) {
        val holdStart = Runnable {
            if (startVoiceInput()) holdActive = true
        }
        b.btnVoice.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    handler.postDelayed(holdStart, 180)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    handler.removeCallbacks(holdStart)
                    if (holdActive) {
                        holdActive = false
                        if (recorder.isRecording) finishVoiceInput()
                    } else {
                        // 短按：交给 OnClickListener 走点击切换
                        v.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    holdActive = false
                    handler.removeCallbacks(holdStart)
                    true
                }
                else -> false
            }
        }
    }

    /**
     * 录音期间的分段循环：攒够一小段（且在停顿处）就送去识别，
     * 结果直接追加到输入框，实现「边说边出字」。
     */
    private fun startChunkLoop() {
        voiceJob?.cancel()
        voiceJob = scope.launch(Dispatchers.IO) {
            var lastCutAt = System.currentTimeMillis()
            while (recorder.isRecording) {
                delay(150)
                val waited = System.currentTimeMillis() - lastCutAt
                val quiet = recorder.level < VOICE_QUIET_LEVEL
                // 有停顿就切（抄近自然断句）；一直不停顿则 4.5 秒硬切
                val shouldCut = (waited >= 1800 && quiet) || waited >= 4500
                if (shouldCut) {
                    lastCutAt = System.currentTimeMillis()
                    recorder.takeChunk()?.let { transcribeChunk(it) }
                }
            }
        }
    }

    /** 识别一小段 PCM 并追加上屏；用 Mutex 保证多段之间顺序不乱 */
    private suspend fun transcribeChunk(pcm: ByteArray) {
        val provider = Prefs.asrProvider()
        if (provider == null) {
            val active = Prefs.activeProvider()
            showVoiceError(
                if (active?.ready != true) "没有可用的 AI 服务，请到设置里配置"
                else "语音识别模型未配置，请到设置里配置后再用"
            )
            return
        }
        asrMutex.withLock {
            val result = runCatching {
                AsrClient.transcribe(
                    provider,
                    VoiceRecorder.toWav(pcm),
                    PredictMemory.hotWords(30),
                    Prefs.voiceLanguage
                )
            }
            val text = result.getOrNull()
            if (!text.isNullOrBlank()) {
                val cleaned = stripFillers(stripEmoji(text))
                withContext(Dispatchers.Main) {
                    // 先判整句指令（「换行」这类），再做标点词替换
                    if (!tryVoiceCommand(cleaned)) {
                        val styled = applySpokenPunct(cleaned)
                        if (isMeaningful(styled)) appendVoiceText(styled)
                    }
                }
            } else if (result.isFailure) {
                // 失败原因要显示出来，否则用户只看到「点了没反应」。
                // 但本轮已经识别出字了，末尾那段的失败就别再弹提示吓人。
                if (voiceChars == 0) {
                    showVoiceError(result.exceptionOrNull()?.message ?: "语音识别失败")
                } else {
                    Diag.d("voice chunk fail (ignored): ${result.exceptionOrNull()?.message}")
                }
            }
        }
    }

    /**
     * 去口癖：删掉句首/句间孤立的「嗯、啊、呃、唔、哦、诶」。
     *
     * 只处理前后有停顿（标点或空格）的语气词，不动句中实义用法，
     * 免得把「啊」这种感叹词或者正常词误删。
     */
    /**
     * 去掉语音模型附带的表情/符号标记。
     *
     * SenseVoice 这类模型会在转写末尾追加情感标签（😊😡），直接上屏会变成乱码一样的存在，
     * 用户还得手动删。中文都在 BMP 内，清掉代理对不会误伤正文。
     */
    private fun stripEmoji(s: String): String =
        s.replace(
            Regex("[\\uD800-\\uDBFF][\\uDC00-\\uDFFF]|[\\u2600-\\u27BF\\uFE00-\\uFE0F\\u200D\\u20E3]"),
            ""
        ).replace(Regex("[ \\t]{2,}"), " ").trim()

    private fun stripFillers(s: String): String {
        var t = s.trim()
        t = t.replace(Regex("^(嗯+|啊+|呃+|唔+|哦+|诶+|唉+|呀+)[，,、\\s]*"), "")
        // 句中语气词连同其后的标点一起删，否则会留下「，，」这种双标点
        t = t.replace(
            Regex("(?<=[，,。！？、,.!?\\s])(嗯+|啊+|呃+|唔+|哦+|诶+|唉+)[，,。！？、,.!?\\s]*"),
            ""
        )
        return t.trim()
    }

    /** 语音说标点：说「逗号」直接出「，」，不用切到符号面板 */
    private fun applySpokenPunct(s: String): String {
        if (s.isEmpty()) return s
        var t = s
        SPOKEN_PUNCT.forEach { (word, mark) -> t = t.replace(word, mark) }
        // 替换可能制造连续标点（「，逗号，」→「，，，」），合并掉
        t = t.replace(Regex("([，。！？、：；])\\1+"), "$1")
        // 句首的孤立标点没有意义
        t = t.replace(Regex("^[，,。！？、：；\\s]+"), "")
        return t
    }

    private val SPOKEN_PUNCT = listOf(
        "逗号" to "，",
        "句号" to "。",
        "问号" to "？",
        "感叹号" to "！",
        "叹号" to "！",
        "顿号" to "、",
        "冒号" to "：",
        "分号" to "；",
        "省略号" to "……"
    )

    /** 在候选栏编码行短暂显示语音失败原因（余额不足 / 网络 / 超时等） */
    private fun showVoiceError(msg: String) {
        handler.post {
            lastAsrError = msg
            val until = System.currentTimeMillis() + VOICE_ERROR_SHOW_MS
            voiceErrorUntil = until
            voiceStatus = "⚠ " + msg
            applyVoiceStatus()
            handler.postDelayed({
                // 时间戳比对才知道是不是「本条」提示到期：期间又失败/又开录音会刷新 until，
                // 旧的延时就不能再动状态行。
                if (System.currentTimeMillis() >= until) {
                    voiceStatus = null
                    // 不能用 applyVoiceStatus()——它开头 `voiceStatus ?: return`，
                    // null 时直接返回，preedit 会一直挂着这条旧提示、候选层也回不来。
                    // 必须走完整刷新，让编码行/候选恢复成当前输入状态。
                    refreshCandidates()
                }
            }, VOICE_ERROR_SHOW_MS)
        }
    }

    /**
     * 语音指令：说完要执行动作而不是上屏。
     *
     * 只认完整短句（去掉标点后整段匹配），不做包含匹配，
     * 否则用户正常说「删除这个文件」会被误当成删除指令。
     */
    private fun tryVoiceCommand(text: String): Boolean {
        val t = text.replace(Regex("[\\s，。！？、,.!?]"), "")
        val action: (() -> Unit)? = when (t) {
            "换行", "回车", "下一行" -> ({ sendEnter() })
            "空格" -> ({ commit(" ") })
            "清空输入框", "全部删掉", "全部删除", "全删" -> ({ clearAllText() })
            "删除刚才那句", "删掉刚才那句", "撤销" -> ({ undoLastCommit() })
            else -> null
        }
        if (action == null) return false
        Diag.d("voice command: $t")
        action()
        return true
    }

    /**
     * 过滤噪声段：纯噪声会被识别成 "######" 之类，
     * 要求至少含一个汉字/字母/数字，避免往输入框里塞垃圾。
     */
    private fun isMeaningful(text: String): Boolean = text.any { it.isLetterOrDigit() }

    /**
     * 语音写字的落点：问 AI 面板开着时写进面板输入框，否则写进宿主 App。
     *
     * 面板里键盘打字本来就走 commit() → insertIntoAskInput()，语音必须跟它一致；
     * 之前这里直接 commitText 到 currentInputConnection，光标明明在面板输入框里，
     * 文字却跑到微信等宿主输入框，就是因为漏了这个分支。
     */
    private fun commitVoice(text: String) {
        if (editingInPanel()) insertIntoAskInput(text) else currentInputConnection?.commitText(text, 1)
    }

    /** 取当前编辑目标的全文与光标位置；面板与宿主的差异都收在这里 */
    private fun voiceTarget(): Pair<String, Int>? {
        if (editingInPanel()) {
            val t = askInput?.text?.toString() ?: return null
            val cur = (askInput?.selectionEnd ?: t.length).coerceIn(0, t.length)
            return t to cur
        }
        val ic = currentInputConnection ?: return null
        val et = runCatching {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull() ?: return null
        val full = et.text?.toString().orEmpty()
        val cur = if (et.selectionEnd in 1..full.length) et.selectionEnd else full.length
        return full to cur
    }

    /** 把光标左侧 len 个字符替换成 text；返回是否真的替换了 */
    private fun replaceBeforeCursor(len: Int, text: String): Boolean {
        if (editingInPanel()) {
            val edit = askInput ?: return false
            val editable = edit.text ?: return false
            val cur = edit.selectionEnd.coerceIn(0, editable.length)
            if (cur < len) return false
            editable.replace(cur - len, cur, text)
            edit.setSelection(cur - len + text.length)
            renderAskPanel()
            return true
        }
        val ic = currentInputConnection ?: return false
        return runCatching {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(len, 0)
            ic.commitText(text, 1)
            ic.endBatchEdit()
            true
        }.getOrDefault(false)
    }

    /** 语音结果直接插入，不触发联想，避免打断正在进行的下一段识别 */
    private fun appendVoiceText(text: String) {
        Diag.d("voice chunk=\"${text}\", len=${text.length}")
        commitVoice(text)
        voiceCommitted.append(text)
        voiceChars += text.length
        voiceStatus = if (recorder.isRecording) {
            val sec = (recorder.elapsedMs / 1000).toInt()
            "● 录音中 %d:%02d · 已上屏 %d 字".format(sec / 60, sec % 60, voiceChars)
        } else {
            null
        }
        if (voiceStatus != null) applyVoiceStatus()
    }

    /** 停止录音 → 识别最后一段 → 收尾 */
    private fun finishVoiceInput() {
        handler.removeCallbacks(autoStopVoice)
        handler.removeCallbacks(voiceTick)
        val tail = recorder.stop()
        updateVoiceIcon()
        recognizing = true
        voiceDots = 0
        handler.post(voiceTick)
        scope.launch {
            // 收最后一段：不论成功、失败还是卡住，界面状态必须在 finally 里复位，
            // 否则用户会一直停在「正在识别」，图标也点不动。
            try {
                withTimeoutOrNull(25_000) {
                    runCatching { voiceJob?.join() }
                    if (tail != null) transcribeChunk(tail)
                } ?: Diag.d("voice tail timeout")
            } catch (e: Exception) {
                Diag.d("voice tail fail: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                recognizing = false
                updateVoiceIcon()
                clearVoiceStatus()
                refreshCandidates()
                Diag.d("voice finish: chars=$voiceChars, status cleared")
            }
            val produced = voiceChars
            if (produced == 0) {
                // 有明确失败原因（余额不足 / Key 无效 / 超时…）就照实说，
                // 别用「没听清」盖掉——用户会以为是自己没说话
                toast(lastAsrError ?: getString(R.string.voice_no_result))
                clearVoiceStatus()
                return@launch
            }
            // 标点/翻译是锦上添花，放到状态复位之后再做，且限时，
            // 不能因为它慢就把键盘锁在「正在识别」。
            withTimeoutOrNull(10_000) {
                if (Prefs.voiceTranslateEnabled) translateVoicePass() else proposeVoiceFix()
            }
        }
    }

    /**
     * 语音纠错候选（对标微信输入法）：识别完不自动改写，而是算出修正版放进候选栏，
     * 用户点一下才替换，避免模型自作主张改坏原文。
     */
    private suspend fun proposeVoiceFix() {
        if (!Prefs.voiceFixSuggest) return
        val raw = voiceCommitted.toString()
        if (raw.length < 4) return
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) return

        val fixed = withContext(Dispatchers.IO) {
            runCatching {
                AiClient.chat(
                    provider = provider,
                    system = VOICE_FIX_PROMPT,
                    user = raw,
                    maxTokens = (raw.length * 2 + 64).coerceAtMost(2000),
                    temperature = 0.05
                ).trim()
            }.getOrNull()
        } ?: return

        if (fixed.isEmpty() || fixed == raw) return
        // 长度突变说明模型在自由发挥，宁可不用
        if (fixed.length > raw.length * 2 + 20 || fixed.length < raw.length / 3) {
            Diag.d("voice fix skipped: raw=${raw.length} fixed=${fixed.length}")
            return
        }
        voiceFix = fixed
        Diag.d("voice fix ready: ${raw.length} -> ${fixed.length}")
        refreshCandidates()
    }

    /** 应用纠错建议：只在原文没被用户改动过时才替换 */
    private fun applyVoiceFix(fix: String) {
        val raw = voiceCommitted.toString()
        voiceFix = null
        if (raw.isEmpty()) {
            refreshCandidates()
            return
        }
        val (full, cursor) = voiceTarget() ?: run {
            refreshCandidates()
            return
        }
        if (cursor < raw.length || full.length < cursor) {
            refreshCandidates()
            return
        }
        if (full.substring(cursor - raw.length, cursor) != raw) {
            toast(getString(R.string.voice_fix_skipped))
            refreshCandidates()
            return
        }
        if (replaceBeforeCursor(raw.length, fix)) {
            Diag.d("voice fix applied: ${raw.length} -> ${fix.length}")
            voiceChars = fix.length
            voiceCommitted.setLength(0)
            voiceCommitted.append(fix)
        } else {
            Diag.e("voice fix apply failed", null)
        }
        refreshCandidates()
    }

    /**
     * 整段标点修正：把本轮语音上屏的文字交给 LLM 整理标点，再原位置替换。
     *
     * 为什么放在结束后而不是每段实时做：
     * 分段识别时每段只有半句，缺乏上下文，实时加标点既慢又不准；
     * 等整段说完再处理，模型能看到完整语义，质量高得多。
     */
    /**
     * 边说边译：说完一整段后，把整段替换成译文。
     * 翻译放在收尾而不是每段实时做——分段翻译会丢上下文，
     * 而且每段多一次调用，延迟会明显拖慢「边说边出字」。
     */
    private suspend fun translateVoicePass() {
        val raw = voiceCommitted.toString()
        if (raw.length < 2) return
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) return
        val target = Prefs.voiceTranslateTarget
        if (target.isBlank()) return

        val translated = withContext(Dispatchers.IO) {
            runCatching { ReplyEngine.translate(provider, raw, target) }.getOrNull()
        } ?: return
        if (translated.isBlank() || translated == raw) return
        if (translated.length > raw.length * 6 + 40) return

        val (full, cursor) = voiceTarget() ?: return
        if (cursor < raw.length || full.length < cursor) return
        if (full.substring(cursor - raw.length, cursor) != raw) return

        if (replaceBeforeCursor(raw.length, translated)) {
            Diag.d("voice translated: ${raw.length} -> ${translated.length}")
            voiceChars = translated.length
            voiceCommitted.setLength(0)
            voiceCommitted.append(translated)
        } else {
            Diag.e("translate apply failed", null)
        }
    }

    private suspend fun applyPunctuationPass() {
        val raw = voiceCommitted.toString()
        if (raw.length < 4) return
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) return

        val fixed = withContext(Dispatchers.IO) {
            runCatching {
                AiClient.chat(
                    provider = provider,
                    system = PUNCT_SYSTEM_PROMPT,
                    user = raw,
                    maxTokens = (raw.length * 2 + 64).coerceAtMost(2000),
                    temperature = 0.05
                ).trim()
            }.getOrNull()
        } ?: return

        // 模型偶尔会顺手改字或加解释，长度差太多就放弃，宁可不改也不能弄坏原文
        if (fixed.isEmpty()) return
        if (fixed.length > raw.length * 2 + 20 || fixed.length < raw.length / 3) {
            Diag.d("punct skipped: raw=${raw.length} fixed=${fixed.length}")
            return
        }
        if (fixed == raw) return

        // 替换前先确认「语音文本还在原处、没被用户改过」，
        // 否则按长度删除会误删用户手动输入的内容
        val (full, cursor) = voiceTarget() ?: return
        if (cursor < raw.length || full.length < cursor) return
        if (full.substring(cursor - raw.length, cursor) != raw) {
            Diag.d("punct skipped: 文本已被用户改动")
            return
        }

        if (replaceBeforeCursor(raw.length, fixed)) {
            Diag.d("punct applied: ${raw.length} -> ${fixed.length}")
            voiceChars = fixed.length
            voiceCommitted.setLength(0)
            voiceCommitted.append(fixed)
        } else {
            Diag.e("punct apply failed", null)
        }
    }

    private val autoStopVoice = Runnable {
        if (recorder.isRecording) finishVoiceInput()
    }

    private fun updateVoiceIcon() {
        val icon = binding?.btnVoice ?: return
        val active = recorder.isRecording || recognizing
        icon.setTextColor(
            if (active) pal.accent else pal.muted
        )
    }

    private fun openAppSettings() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null)
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    // endregion

    // region 键盘绘制

    private fun renderKeyboard() {
        val b = binding ?: run { Diag.e("renderKeyboard: binding=null"); return }
        b.keyboardPane.removeAllViews()
        deleteKeyView = null
        semiSlotView = null
        val rows = when (page) {
            Page.LETTERS -> if (layout == Prefs.LAYOUT_QWERTY) letterRows() else t9Rows()
            Page.SYMBOLS -> symbolRows()
            Page.SYMBOLS2 -> symbolRows2()
            Page.SYMBOLS3 -> symbolRows3()
            Page.SYMBOLS4 -> symbolRows4()
            Page.SYMBOLS5 -> symbolRows5()
            Page.EMOJI -> emojiRows()
        }
        val rowHeight = dp(if (page == Page.LETTERS && layout != Prefs.LAYOUT_QWERTY) 52 else keyRowHeightDp)
        rows.forEach { spec ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    rowHeight
                )
                setPadding(dp(spec.paddingDp), 0, dp(spec.paddingDp), 0)
            }
            spec.keys.forEach { key ->
                if (key.action is KeyAction.Spacer) {
                    row.addView(
                        View(this),
                        LinearLayout.LayoutParams(0, 1, key.weight)
                    )
                } else {
                    row.addView(buildKey(key))
                }
            }
            b.keyboardPane.addView(row)
        }
        updateSemiSlot()
        Diag.d("renderKeyboard done $page")
    }

    private fun buildKey(spec: KeySpec): TextView {
        // 中英切换键要在一格里同时画「中 英 + 连线 + 当前高亮」，用自定义绘制
        val key: TextView = if (spec.action is KeyAction.ToggleChinese) {
            LangKeyView(this).apply {
                chinese = this@AiImeService.chinese
                palette = this@AiImeService.pal
            }
        } else {
            TextView(this)
        }
        key.apply {
            // 不留 margin：留白交给背景的 InsetDrawable，整格都是可点区域
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, spec.weight)
            gravity = Gravity.CENTER
            text = spec.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, spec.textSize)
            includeFontPadding = false
            isClickable = true
            isFocusable = false
            background = when {
                spec.accent -> SkinDrawables.keyAccentInset(pal)
                spec.highlight -> SkinDrawables.pillAccentInset(pal)
                else -> SkinDrawables.keyInset(pal)
            }
            setTextColor(
                when {
                        spec.accent -> pal.onAccent
                        spec.highlight -> pal.accent
                        else -> pal.onSurface
                    }
            )
        }
        if (spec.action is KeyAction.Shift) semiSlotView = key
        if (spec.action is KeyAction.Delete) deleteKeyView = key
        // 无障碍点击（TalkBack）走这条；手指触摸在 ACTION_DOWN 里就已经出字，不会落到这里
        key.setOnClickListener {
            tapFeedback(it)
            onKey(tapActionOf(spec))
        }
        when (spec.action) {
            // 空格要保留点按出空格 + 长按拖光标，中英键长按是切方案，都不能按下即触发
            is KeyAction.Space -> setupSpaceCursorDrag(key)
            is KeyAction.ToggleChinese -> key.setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                showSchemaPanel()
                true
            }
            else -> bindPressToType(key, spec)
        }
        return key
    }

    /**
     * 键位触摸：按下（ACTION_DOWN）即出字，不等抬起。
     *
     * 原来走 setOnClickListener，要等手指抬起才响应，有两个毛病：
     * 一是每一下都比主流输入法慢半拍，打字像隔着层棉花；
     * 二是抬起前手指只要滑出 touchSlop，整次点击就被取消 —— 快速连打时
     * 手指出字后顺势滑向下一键，这一次按键就整颗丢了。
     *
     * 现在 DOWN 阶段直接出字并吃掉这次触摸：滑动只影响视觉回弹，不影响输入。
     */
    private fun bindPressToType(key: TextView, spec: KeySpec) {
        // 长按语义：⌫ 清空整个输入框（和改造前一致，走的是长按而不是抬起后的 click），
        // ⇧ 长按直接锁大写，比连点两下好按
        var held = false
        val longPress: Runnable? = when (spec.action) {
            is KeyAction.Delete -> Runnable {
                if (held) {
                    key.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    clearAllText()
                }
            }
            is KeyAction.Shift -> Runnable {
                // 组合态下这格是分号，长按不该把大写锁打开
                if (held && !semiSlotActive) {
                    key.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    shift = true
                    shiftLock = true
                    applyShiftVisual()
                    refreshCandidates()
                }
            }
            else -> null
        }
        val longPressDelay = ViewConfiguration.getLongPressTimeout().toLong()
        key.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    held = true
                    // 手动置 pressed：消费掉事件后 View 自己不再更新状态，涟漪得自己踢一脚
                    v.isPressed = true
                    v.scaleX = PRESS_SCALE
                    v.scaleY = PRESS_SCALE
                    tapFeedback(v)
                    onKey(tapActionOf(spec))
                    longPress?.let { handler.postDelayed(it, longPressDelay) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    held = false
                    longPress?.let { handler.removeCallbacks(it) }
                    v.isPressed = false
                    v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(90)
                        .setInterpolator(android.view.animation.DecelerateInterpolator())
                        .start()
                    true
                }
                else -> true
            }
        }
    }

    /** 左下角那个键在组合态下变成「;」，点它要出分号而不是切 shift。 */
    private fun tapActionOf(spec: KeySpec): KeyAction =
        if (spec.action is KeyAction.Shift && semiSlotActive) KeyAction.Text(";") else spec.action

    /**
     * 按键反馈：震动 + 按键音，强弱都由用户在设置里调（见 KeyFeedback）。
     * 两个开关独立，用户可以只要其中一个。
     */
    private fun tapFeedback(v: View) {
        KeyFeedback.tap(v.context)
    }

    /**
     * 空格键拖拽移动光标。
     * 按下不消费事件（保留正常点击出空格），滑过阈值后接管并阻止这次上屏。
     */
    private fun setupSpaceCursorDrag(key: TextView) {
        val threshold = dp(6).toFloat()
        var downX = 0f
        var lastX = 0f
        var dragging = false

        key.setOnTouchListener { v, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    lastX = event.rawX
                    dragging = false
                    false
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!dragging) {
                        if (Math.abs(event.rawX - downX) < threshold) return@setOnTouchListener false
                        dragging = true
                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    }
                    val delta = event.rawX - lastX
                    val steps = (delta / dp(9)).toInt()
                    if (steps != 0) {
                        moveCursor(steps)
                        lastX += steps * dp(9)
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = dragging
                    dragging = false
                    // 拖动过就不让这次触摸落到 onClick，避免多出一个空格
                    wasDragging
                }
                else -> false
            }
        }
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
            val raw = voiceCommitted.toString()
            if (raw.isEmpty()) return
            val (full, cursor) = voiceTarget() ?: return
            if (cursor < raw.length || full.length < cursor) return
            if (full.substring(cursor - raw.length, cursor) != raw) return
            if (replaceBeforeCursor(raw.length, "")) {
                voiceCommitted.setLength(0)
                voiceChars = 0
                Diag.d("undo ask voice: ${raw.length}")
            }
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
     * 左下角那个键：还没开始输入时是 ⇧，一旦开始组合就把位置让给分号。
     * 双拼打 ing 要按分号，字母区腾不出稳定位置，借这个不常用的键最划算。
     *
     * 这里固定按 ⇧ 建键，组合态只改这一格的文字和点击语义（见 [updateSemiSlot]），
     * 不能再靠重建整块键盘去换字——重建会拆掉正在按的键，正是丢键的来源之一。
     */
    private fun shiftSlotKey(width: Float = 1.3f): KeySpec =
        KeySpec("⇧", width, KeyAction.Shift, highlight = shift, textSize = 17f)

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

    /** 组合态开始/结束时，只把左下角那格在 ⇧ 和 ; 之间换掉。 */
    private fun updateSemiSlot() {
        val key = semiSlotView ?: return
        if (semiSlotActive) {
            key.text = ";"
            key.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            // 这格此刻是分号，不该再带着大小写的底色
            key.background = SkinDrawables.keyInset(pal)
            key.setTextColor(pal.onSurface)
        } else {
            key.text = "⇧"
            key.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            applyShiftVisual()
        }
    }

    /**
     * 只改 ⇧ 这一格的样子，不重建键盘。
     * 键面字母固定大写之后，这里就是唯一能看出「现在会不会打大写」的地方：
     * 锁定用实心强调色，一次性用浅色胶囊，关着就是普通键。
     */
    private fun applyShiftVisual() {
        val key = semiSlotView ?: return
        key.background = when {
            shiftLock -> SkinDrawables.keyAccentInset(pal)
            shift -> SkinDrawables.pillAccentInset(pal)
            else -> SkinDrawables.keyInset(pal)
        }
        key.setTextColor(
            when {
                shiftLock -> pal.onAccent
                shift -> pal.accent
                else -> pal.onSurface
            }
        )
    }

    /**
     * 字母键：键面恒为大写，跟 iOS / Gboard 以及自家九宫格的 ABC 字母组一致。
     * 注意键位是在建键盘时一次性生成的，[KeyAction.Text] 里只放小写字母原文；
     * 上屏时再按当时的 shift 决定大小写（见 [onKey]），否则大小写会被烘死在键位上，
     * 切换 shift 不重建键盘就永远打大写。
     */
    private fun charKey(c: Char): KeySpec =
        KeySpec(c.uppercaseChar().toString(), 1f, KeyAction.Text(c.toString()), textSize = KEY_LABEL_SIZE)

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

    /** 九宫格：2-9 每键对应一组字母，按键直接喂数字码给 Rime 的 t9_pinyin / t9_wubi 方案。 */
    private fun t9Rows(): List<RowSpec> {
        fun digitKey(digit: String, letters: String, size: Float = 15f): KeySpec {
            val label = if (letters.isEmpty()) digit else "$digit\n$letters"
            return KeySpec(label, 1f, KeyAction.Text(digit), textSize = size)
        }
        return listOf(
            RowSpec(listOf(
                KeySpec("，", 1f, KeyAction.Text(","), textSize = 18f),
                digitKey("2", "ABC"),
                digitKey("3", "DEF")
            )),
            RowSpec(listOf(
                digitKey("4", "GHI"),
                digitKey("5", "JKL"),
                digitKey("6", "MNO")
            )),
            RowSpec(listOf(
                digitKey("7", "PQRS"),
                digitKey("8", "TUV"),
                digitKey("9", "WXYZ")
            )),
            RowSpec(listOf(
                KeySpec("空格", 1f, KeyAction.Space, textSize = 13f),
                KeySpec("", 1f, KeyAction.ToggleChinese, highlight = chinese),
                KeySpec("⌫", 1f, KeyAction.Delete, textSize = 17f)
            )),
            RowSpec(listOf(
                KeySpec("123", 1f, KeyAction.ToSymbols, textSize = 13f),
                KeySpec(".", 1f, KeyAction.Text("."), textSize = 18f),
                KeySpec(enterLabel(), 1f, KeyAction.Enter, accent = true, textSize = 13f)
            ))
        )
    }

    /** 设置页改了布局/方案后，下一次刷新立刻跟上，不用等重新弹键盘。 */
    private fun syncLayoutIfNeeded() {
        val want = Prefs.keyboardLayout
        if (want == layout) return
        Diag.d("layout changed $layout -> $want")
        layout = want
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

    /**
     * 全键盘：四行都按 10 格等分，键宽才会上下对齐。
     *
     * 第二行不再放撇号（符号页里有），改成两侧各 0.5 的留白，跟 iOS / 搜狗 / 微信一致；
     * 第三行 ⇧、⌫ 各 1.5，正好补满 10 格。以前三行分别是 10 / 10.5 / 9.6 格，
     * 字母宽窄差 5%，底行还差 10%，一眼就能看出不齐。
     */
    private fun letterRows(): List<RowSpec> = listOf(
        RowSpec("qwertyuiop".map { charKey(it) }),
        RowSpec(
            listOf(KeySpec("", 0.5f, KeyAction.Spacer)) +
                "asdfghjkl".map { charKey(it) } +
                listOf(KeySpec("", 0.5f, KeyAction.Spacer))
        ),
        RowSpec(
            listOf(shiftSlotKey(1.5f)) + "zxcvbnm".map { charKey(it) } + listOf(
                KeySpec("⌫", 1.5f, KeyAction.Delete, textSize = 19f)
            )
        ),
        RowSpec(bottomRowKeys())
    )

    /**
     * 字母页底行，合计 10 格。
     *
     * 去掉常驻的「；」（符号页第 1 屏就有，而且组合态它已经会顶替左下角 ⇧），
     * 把空间让给空格和表情直达：空格 3.95 格 ≈ 39.5%，和微信键盘差不多。
     * 逗号句号的键面跟着中英切换走，中文模式显示「，」「。」，
     * 否则键面写着 "." 实际打出「。」，用户会以为自己打的是英文句点。
     */
    private fun bottomRowKeys(): List<KeySpec> = listOf(
        KeySpec("123", 1.1f, KeyAction.ToSymbols, textSize = 16f),
        KeySpec("😊", 0.85f, KeyAction.ToEmoji, textSize = 18f),
        KeySpec(punctLabel(","), 0.85f, KeyAction.Text(","), textSize = 20f),
        KeySpec("空格", 3.95f, KeyAction.Space, textSize = 15f),
        KeySpec(punctLabel("."), 0.85f, KeyAction.Text("."), textSize = 20f),
        // 中英切换贴在空格右侧，键面由 LangKeyView 自己画
        KeySpec("", 1.1f, KeyAction.ToggleChinese, highlight = chinese),
        KeySpec(enterLabel(), 1.3f, KeyAction.Enter, accent = true, textSize = 15f)
    )

    /** 逗号/句号键面：中文模式显示全角，跟实际输出一致。 */
    private fun punctLabel(halfShape: String): String = when {
        !chinese -> halfShape
        halfShape == "," -> "，"
        else -> "。"
    }

    /** 表情页：常用 emoji，点一下直接上屏 */
    private fun emojiRows(): List<RowSpec> {
        val faces = listOf("😀", "😂", "🤣", "😊", "😍", "😘", "😎", "🤔", "😅", "😭")
        val hands = listOf("👍", "👎", "👏", "🙏", "💪", "🤝", "✌️", "👌", "🫶", "🤞")
        val misc = listOf("❤️", "💔", "🔥", "⭐", "🎉", "🎁", "☕", "🌙", "☀️", "🍀")
        return listOf(
            RowSpec(faces.map { KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE) }),
            RowSpec(hands.map { KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE) }),
            RowSpec(misc.map { KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE) }),
            symbolBottomRow(backToSymbolsKey())
        )
    }

    /**
     * 符号页统一底部行：ABC / 空格 / 回车 + 翻页键，合计 10 格，跟字母页等宽。
     *
     * 翻页键上直接写「第几页/共几页」，替代原来的「»」：以前只能一路点着翻，
     * 翻到第几屏全凭记忆，找表情要连点四次。
     */
    private fun symbolBottomRow(nav: KeySpec? = null): RowSpec = RowSpec(
        listOf(
            KeySpec("ABC", 1.3f, KeyAction.ToLetters, textSize = 15f),
            KeySpec(punctLabel(","), 0.9f, KeyAction.Text(","), textSize = 20f),
            KeySpec("空格", 4.5f, KeyAction.Space, textSize = 15f),
            KeySpec(punctLabel("."), 0.9f, KeyAction.Text("."), textSize = 20f),
            nav ?: nextSymbolKey(),
            KeySpec(enterLabel(), 1.5f, KeyAction.Enter, accent = true, textSize = 15f)
        )
    )

    /** 翻页键：键面即页码，点一下翻下一页。 */
    private fun nextSymbolKey(): KeySpec = KeySpec(
        "${symbolPageIndex()}/$SYMBOL_PAGE_COUNT", 0.9f, KeyAction.NextSymbol, textSize = 13f
    )

    private fun symbolPageIndex(): Int = when (page) {
        Page.SYMBOLS -> 1
        Page.SYMBOLS2 -> 2
        Page.SYMBOLS3 -> 3
        Page.SYMBOLS4 -> 4
        Page.SYMBOLS5 -> 5
        else -> 1
    }

    /** 表情页的翻页键换成返回箭头，点一下回符号首页。 */
    private fun backToSymbolsKey(): KeySpec =
        KeySpec("‹", 0.9f, KeyAction.ToSymbols, textSize = 17f)

    /**
     * 符号页 1：中文标点。原来第一屏是 1-0 和 @#$，中文标点要再翻一屏，
     * 但数字已经有 123 入口，标点才是点「符号」时最想找的东西。
     */
    private fun symbolRows(): List<RowSpec> = listOf(
        RowSpec(listOf("，", "。", "？", "！", "、", "；", "：", "\u201C", "\u201D", "…").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
        }),
        RowSpec(
            listOf("（", "）", "《", "》", "【", "】", "「", "」", "·").map {
                KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
            } + listOf(KeySpec("⌫", 1f, KeyAction.Delete, textSize = 19f))
        ),
        RowSpec(listOf("—", "～", "‘", "’", "￥", "＄", "％", "＃", "＆", "＊").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
        }),
        symbolBottomRow()
    )

    /** 符号页 2：数字与西文符号（原来符号页 1 的内容，行宽对齐到 10 格）。 */
    private fun symbolRows2(): List<RowSpec> = listOf(
        RowSpec("1234567890".map { KeySpec(it.toString(), 1f, KeyAction.Text(it.toString()), textSize = KEY_LABEL_SIZE) }),
        RowSpec(listOf("@", "#", "$", "%", "&", "*", "-", "+", "=", "/").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
        }),
        RowSpec(
            listOf("(", ")", "[", "]", "{", "}", "<", ">").map {
                KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
            } + listOf(KeySpec("⌫", 2f, KeyAction.Delete, textSize = 19f))
        ),
        symbolBottomRow()
    )

    /** 符号页 3：括号 / 书名号。原页 2 里第三个只剩 9 个键、右边空一列，这里补齐。 */
    private fun symbolRows3(): List<RowSpec> = listOf(
        RowSpec(listOf("〈", "〉", "『", "』", "〔", "〕", "〖", "〗", "\u301D", "\u301E").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
        }),
        RowSpec(
            listOf("‘", "’", "‹", "›", "«", "»", "～", "·").map {
                KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
            } + listOf(KeySpec("⌫", 2f, KeyAction.Delete, textSize = 19f))
        ),
        // 首键是全角空格：直接拿全角空格当键面等于画一个空键，看着像少了一个键，
        // 所以键面用 U+2423 的「␣」，上屏仍然是全角空格。
        RowSpec(
            listOf(KeySpec("␣", 1f, KeyAction.Text("\u3000"), textSize = KEY_LABEL_SIZE)) +
                listOf("♪", "♫", "☀", "☁", "★", "☆", "✓", "✗", "→").map {
                    KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
                }
        ),
        symbolBottomRow()
    )

    /** 符号页 4：罗马数字 + 圈号 + 全角数字 */
    private fun symbolRows4(): List<RowSpec> = listOf(
        RowSpec(listOf("Ⅰ", "Ⅱ", "Ⅲ", "Ⅳ", "Ⅴ", "Ⅵ", "Ⅶ", "Ⅷ", "Ⅸ", "Ⅹ").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
        }),
        RowSpec(listOf("ⅰ", "ⅱ", "ⅲ", "ⅳ", "ⅴ", "ⅵ", "ⅶ", "ⅷ", "ⅸ", "ⅹ").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
        }),
        RowSpec(listOf("①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨", "⑩").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
        }),
        symbolBottomRow()
    )

    /** 符号页 5：数学运算 / 箭头 / 货币 / 单位。第一行原来有 11 个键，比别的行窄 10%。 */
    private fun symbolRows5(): List<RowSpec> = listOf(
        RowSpec(listOf("±", "×", "÷", "≠", "≤", "≥", "≈", "∞", "√", "∑").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
        }),
        RowSpec(
            listOf("∫", "→", "←", "↑", "↓", "↔", "↕", "⇒").map {
                KeySpec(it, 1f, KeyAction.Text(it), textSize = KEY_LABEL_SIZE)
            } + listOf(KeySpec("⌫", 2f, KeyAction.Delete, textSize = 19f))
        ),
        RowSpec(listOf("￥", "€", "£", "¢", "₩", "₽", "₹", "°", "℃", "℉").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = 19f)
        }),
        symbolBottomRow()
    )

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
            askInput?.setText("")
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
        when (action) {
            is KeyAction.Text -> {
                // 大小写在按下的这一刻才定：键位是建键盘时生成的，不能提前烘死
                val raw = action.value
                val text = if (shift && raw.length == 1 && raw[0] in 'a'..'z') {
                    raw.uppercase()
                } else {
                    raw
                }
                onText(text)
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
            KeyAction.ToSymbols -> {
                page = Page.SYMBOLS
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
            KeyAction.NextSymbol -> {
                val target = when (page) {
                    Page.SYMBOLS -> Page.SYMBOLS2
                    Page.SYMBOLS2 -> Page.SYMBOLS3
                    Page.SYMBOLS3 -> Page.SYMBOLS4
                    Page.SYMBOLS4 -> Page.SYMBOLS5
                    // 表情有自己的直达键，循环翻页回到标点首页就好
                    else -> Page.SYMBOLS
                }
                Diag.d("nextSymbol $page -> $target")
                page = target
                renderKeyboard()
                Diag.d("nextSymbol rendered $page")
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
        }
    }

    /** 字母/标点：中文模式先喂给 Rime，未被吞掉才原样上屏。 */
    private fun onText(text: String) {
        binding?.let { hideToolsHint(it) }
        // emoji 是代理对，逐 char 喂给 Rime 只会被当成乱码，直接上屏
        if (text.any { it.isSurrogate() }) {
            commit(text)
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
    }

    private fun onSpace() {
        // 引擎还没就绪：空格先记下来，等 flush 时按正常空格语义选首候选
        if (pendingKeys.isNotEmpty()) {
            pendingKeys.append(' ')
            refreshCandidates()
            return
        }
        if (chinese && RimeEngine.isReady && RimeEngine.isComposing()) {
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
        } else {
            commit(" ")
        }
    }

    /** 只从汉字上屏里学习联想，避免拼音散字/标点/语音长句污染用户习惯。 */
    private fun isLearnableWord(s: String): Boolean =
        s.length in 1..8 && s.all { ch ->
            ch in '\u3400'..'\u9fff' || ch in '\uF900'..'\uFAFF'
        }

    private fun commit(text: String) {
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

        if (!chinese) {
            lastCommittedWord = null
            spaceBeforeNext = false
        } else if (blank) {
            // 空格只是分隔符：不清掉前文，并让下一次学到的候选带上它
            if (text.isNotEmpty()) spaceBeforeNext = true
        } else {
            val word = text.trim()
            if (isLearnableWord(word)) {
                val prev = lastCommittedWord
                if (prev != null && prev != word && isLearnableWord(prev)) {
                    val learned = if (spaceBeforeNext && !word.startsWith(" ")) " $word" else word
                    val tRec = System.nanoTime()
                    PredictEngine.record(prev, learned)
                    Perf.mark("commit.record", tRec)
                    Diag.d("predict learn '$prev' -> '$learned'")
                }
                lastCommittedWord = word
                spaceBeforeNext = false
            }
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
    }

    // 「长按可清空」提示：连续删除达到阈值才提醒一次
    private var deleteStreak = 0
    private var deleteStreakAt = 0L
    private var clearHintPending = false

    /** 删除键的视图引用，用于提示时做脉冲高亮 */
    private var deleteKeyView: TextView? = null
    private var deletePulse: android.animation.ObjectAnimator? = null

    private fun countDeleteForHint() {
        val now = System.currentTimeMillis()
        if (now - deleteStreakAt > 1500) deleteStreak = 0
        deleteStreak++
        deleteStreakAt = now
        if (deleteStreak >= 6 && !clearHintPending && !Prefs.clearHintShown) {
            clearHintPending = true
            Prefs.clearHintShown = true
            showClearHint()
        }
    }

    /**
     * 提示「长按 ⌫ 可清空」。
     * 提示放在候选栏而不是 Toast：用户删字时视线在键盘上，
     * 候选栏就在键盘正上方，比屏幕中部的 Toast 更容易被看到。
     */
    private fun showClearHint() {
        candidateBar ?: return
        val preedit = preeditView ?: return
        if (!keyboardVisible) return
        applyBarSwap(true)
        preedit.visibility = View.VISIBLE
        preedit.text = getString(R.string.hint_long_press_delete)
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
        val key = deleteKeyView ?: return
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
            ic.deleteSurroundingText(emojiSafeUnitsBefore(before, 1), 0)
        }
        refreshCandidates()
    }

    private val ZWJ = 0x200D

    /**
     * 退格要删「一个字」，不是「一个 char」。
     *
     * deleteSurroundingText(1) 删的是一个 UTF-16 单元，emoji 是代理对，删一半只会留下
     * 半个字符（真机上表现为按一下没反应，得连按两下才干净）。所以按码点往前数：
     * 代理对算 2，肤色/变体选择符/键帽跟着主字符一起删，家庭和职业类 ZWJ 组合整串删掉。
     */
    private fun emojiSafeUnitsBefore(text: CharSequence?, fallback: Int): Int {
        if (text.isNullOrEmpty()) return fallback
        var i = text.length
        var units = 0
        while (i > 0) {
            // 尾部的修饰符先吃掉（VS16、肤色、键帽、标签字符）
            while (i > 0 && isEmojiModifier(Character.codePointBefore(text, i))) {
                val cp = Character.codePointBefore(text, i)
                val c = Character.charCount(cp)
                i -= c
                units += c
            }
            if (i == 0) break
            val cp = Character.codePointBefore(text, i)
            val c = Character.charCount(cp)
            i -= c
            units += c
            // 「人 + ZWJ + 人」这种连写：继续往前吃一个零宽连接符和它前面的人
            if (i > 0 && Character.codePointBefore(text, i) == ZWJ) {
                i -= 1
                units += 1
                continue
            }
            break
        }
        return units.coerceAtLeast(fallback)
    }

    private fun isEmojiModifier(cp: Int): Boolean =
        cp == 0x20E3 ||                       // 键帽组合符
            cp in 0xFE00..0xFE0F ||           // 变体选择符（❤️ 这类）
            cp in 0x1F3FB..0x1F3FF ||         // 肤色
            cp in 0xE0020..0xE007F           // 旗帜的标签字符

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

    private fun generate(manual: Boolean, skipAccessCheck: Boolean = false) {
        val b = binding ?: return
        if (generating) return
        val provider = Prefs.activeProvider()
        if (provider == null || !provider.ready) {
            showSetupPrompt()
            if (manual) toast(getString(R.string.toast_need_key))
            return
        }
        // 手动点「重新生成」时检查可用性：没授权就引导，授权了但当前页没内容就提醒
        if (manual && !skipAccessCheck) {
            if (!ScreenReaderService.isEnabled(this)) {
                promptScreenAccess(
                    onProceed = { generate(manual = true, skipAccessCheck = true) }
                )
                return
            }
            if (ScreenContextStore.current == null) {
                val blocked = ScreenContextStore.lastEmptyLabel
                toast(
                    if (blocked != null) getString(R.string.kb_context_blocked_toast, blocked)
                    else getString(R.string.kb_need_context)
                )
            }
        }
        val ctx = ScreenContextStore.current
        if (ctx == null && !manual) {
            showPlaceholder(contextPlaceholderHint(), contextHintAction())
            return
        }
        val draft = currentInputConnection?.getTextBeforeCursor(120, 0)?.toString()?.trim().orEmpty()

        Diag.d("generate manual=$manual provider=${provider.name}/${provider.model} lines=${ctx?.lines?.size ?: 0} draft=${draft.take(30)}")
        lastSuggestedSignature = ctx?.signature
        generating = true
        b.progress.visibility = View.VISIBLE
        showPlaceholder(getString(R.string.kb_generating))

        scope.launch {
            val result = runCatching {
                ReplyEngine.suggest(provider, ctx, draft, Prefs.suggestCount, Prefs.tone)
            }
            generating = false
            b.progress.visibility = View.GONE
            result.onSuccess { list ->
                Diag.d("suggest ${list.size}: ${list.joinToString(" | ")}")
                suggestions = list
                renderSuggestions(list)
            }.onFailure { e ->
                Diag.e("generate failed", e)
                val msg = when (e) {
                    is AiException -> e.message
                    else -> e.message ?: "未知错误"
                }
                // 公共试用通道没有配额保障，被限流时要说清楚换哪条路，而不是甩一串 503
                val hint = if (provider.id == Prefs.ID_TRIAL && msg != null &&
                    (msg.contains("503") || msg.contains("429") || msg.contains("limit"))
                ) {
                    "\n\n试用 AI 正在限流。去「设置 → 模型服务商」配一个自己的模型，" +
                        "智谱 GLM 的 Flash 档免费，填个 Key 就能用。"
                } else {
                    ""
                }
                showPlaceholder(getString(R.string.toast_generate_failed, msg.toString()) + hint)
            }
        }
    }

    private fun renderSuggestions(list: List<String>) {
        val b = binding ?: return
        b.suggestList.removeAllViews()
        list.forEach { text -> b.suggestList.addView(chipView(text)) }
    }

    // 短语候选已并入候选复用池（见 bindChips / styleChip，kind = CHIP_PHRASE）

    private fun chipView(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setTextColor(pal.onSurface)
        background = SkinDrawables.chip(pal)
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(14), dp(10), dp(14), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(6) }
        setOnClickListener {
            tapFeedback(it)
            commit(this.text.toString())
        }
        setOnLongClickListener {
            showReplyActions(this)
            true
        }
    }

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
    private fun rewriteChip(view: TextView, instruction: String) {
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) {
            toast(getString(R.string.voice_need_provider))
            return
        }
        val original = view.text.toString()
        view.alpha = 0.5f
        scope.launch {
            val result = runCatching {
                ReplyEngine.rewrite(provider, original, instruction)
            }.getOrNull()
            view.alpha = 1f
            if (!result.isNullOrBlank()) view.text = result
            else toast(getString(R.string.voice_failed))
        }
    }

    /**
     * 候选区占位文字。
     *
     * @param onClick 非空时在下面补一行可点的「去开启」。原来这里只有一段灰字说明，
     *                写完「点上方状态栏」就没下文了，用户还是找不到入口；另外说明文字
     *                会被 2 行截断，带入口的这种放宽到 4 行。
     */
    private fun showPlaceholder(text: String, onClick: (() -> Unit)? = null) {
        val b = binding ?: return
        b.suggestList.removeAllViews()
        b.progress.visibility = if (generating) View.VISIBLE else View.GONE
        b.suggestList.addView(TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(pal.muted)
            setPadding(dp(4), dp(8), dp(8), dp(8))
            maxLines = if (onClick == null) 2 else 4
            ellipsize = TextUtils.TruncateAt.END
        })
        if (onClick != null) {
            b.suggestList.addView(panelText(getString(R.string.kb_go_enable), pal.accent, 12f).apply {
                setPadding(dp(4), 0, dp(8), dp(6))
                isClickable = true
                setOnClickListener { onClick() }
            })
        }
    }

    /**
     * 新用户还没有可用模型时，给一张能点的卡片。
     * 只写一行灰字的话，没人知道该去哪儿填 Key —— 键盘上没有别的设置入口。
     */
    private fun showSetupPrompt() {
        val b = binding ?: return
        b.suggestList.removeAllViews()
        b.progress.visibility = View.GONE

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = SkinDrawables.cardClick(pal)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            setOnClickListener { openSettings() }
        }
        card.addView(TextView(this).apply {
            text = getString(R.string.kb_setup_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(pal.onSurface)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        card.addView(TextView(this).apply {
            text = getString(R.string.kb_setup_body)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(pal.muted)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(5), 0, 0)
        })
        card.addView(TextView(this).apply {
            text = getString(R.string.kb_setup_also)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(pal.muted)
            setPadding(0, dp(5), 0, 0)
        })
        card.addView(TextView(this).apply {
            text = getString(R.string.kb_setup_action)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(pal.accent)
            setPadding(0, dp(9), 0, 0)
        })
        b.suggestList.addView(card)
    }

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
        handler.post { renderUpdateBar(b, fake) }
        Diag.d("debug update bar shown ${fake.displayName}")
    }

    /**
     * 仅调试用：把候选栏的显隐与各行高度打出来，免截图判断有没有残留空行。
     *
     * 除了写 logcat，还会落到 files/bar.txt —— 本机（iQOO Z1）的 logcat 是空的，
     * 只写日志等于什么都看不到，排布局问题只能靠 run-as 读文件。
     */
    fun debugDumpBar() {
        val bar = candidateBar ?: return
        val lines = StringBuilder()
        // 顺便打出「重排后」的候选顺序，验证记忆有没有把上次选的字提到第一位
        RimeEngine.composition()?.let { comp ->
            val pickCode = RimeEngine.rawInput()
            val ordered = orderCandidates(comp.candidates, pickCode)
            lines.append("ORDER code='").append(pickCode).append("' → ")
                .append(ordered.take(8).joinToString("|") { "${it.text}@${it.pageIndex}" })
                .append('\n')
        }
        val kids = (0 until bar.childCount).joinToString(" | ") { i ->
            val c = bar.getChildAt(i)
            "#$i ${c.javaClass.simpleName} vis=${c.visibility} h=${c.height}"
        }
        lines.append("BAR vis=${bar.visibility} h=${bar.height} [$kids] ")
            .append("swapActive=$barSwapActive hostH=${swapHost?.height} ")
            .append("rowKids=${candidateRow?.childCount} pageRowVis=${pageRow?.visibility} ")
            .append("preeditVis=${preeditView?.visibility} preedit='${preeditView?.text}' ")
            .append("scrollVis=${candidateScroll?.visibility}")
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
                    "swapTop=${swapHost?.top} swapH=${swapHost?.height} " +
                    "stateH=${swapHost?.getChildAt(0)?.height} " +
                    "barH=${swapHost?.getChildAt(1)?.height} " +
                    "rootH=${sb.root.height} kbH=${sb.kbColumn.height}\n"
            )
        }
        Diag.d(lines.toString())
        runCatching { java.io.File(filesDir, "bar.txt").writeText(lines.toString()) }
    }

    // region 问 AI 面板（输入框放在键盘里，不弹对话框）

    private fun setupAskPanel(b: ViewKeyboardBinding) {
        val pane = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            visibility = View.GONE
            setBackgroundColor(pal.surface)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }

        column.addView(
            panelText(getString(R.string.ask_ai_dialog_hint), pal.muted, 11f).apply {
                setPadding(0, 0, 0, dp(6))
            }
        )

        // 记忆提示行：有上文时才出现，点了立刻开新对话
        val ctxLine = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(pal.accent)
            setPadding(0, 0, 0, dp(4))
            visibility = View.GONE
            setOnClickListener {
                AiMemory.clear()
                renderAskCtx()
                toast(getString(R.string.ask_ai_ctx_cleared))
            }
        }
        column.addView(ctxLine)
        askCtxView = ctxLine

        // 真可编辑的输入框：点一下能放光标、能选中，键盘输入按光标位置插入
        val question = android.widget.EditText(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(pal.onSurface)
            setHintTextColor(pal.muted)
            hint = getString(R.string.ask_ai_hint)
            background = SkinDrawables.field(pal)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            minHeight = dp(40)
            maxLines = 3
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSingleLine = false
            isFocusable = true
            isFocusableInTouchMode = true
            setShowSoftInputOnFocus(false)
            setSelectAllOnFocus(false)
            // 用户点了这个框＝光标就在这儿：上屏/删除都改投面板
            setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    askCursor = true
                    askCursorGuardAt = System.currentTimeMillis()
                }
                false // 返回 false，交给 EditText 自己处理点击/光标
            }
            // 真拿到焦点时再确认一次（是否触发取决于机型的输入法窗口焦点策略）
            setOnFocusChangeListener { _, has -> if (has) askCursor = true }
        }
        column.addView(question, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) })

        // 附图预览：有图才出现，点一下就移除，避免用户不知道怎么撤销
        val previewRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(2), dp(6), dp(2), 0)
            setOnClickListener { clearAskImage() }
        }
        val thumb = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            background = SkinDrawables.key(pal)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }
        previewRow.addView(thumb)
        previewRow.addView(panelText(getString(R.string.ask_ai_image_added), pal.muted, 11.5f)
            .apply { setPadding(dp(8), 0, 0, 0) })
        column.addView(previewRow)
        askImagePreviewRow = previewRow
        askImagePreview = thumb

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        buttons.addView(hwButton(getString(R.string.hw_clear)) {
            askInput?.setText("")
            renderAskPanel()
        }, btnParams(1f))
        buttons.addView(hwButton(getString(R.string.hw_close)) {
            closeAskPanel()
        }, btnParams(1f))
        askImageButton = hwButton(getString(R.string.ask_ai_image)) {
            startAskImagePick(true)
        }.also { buttons.addView(it, btnParams(1f)) }
        // 四个按钮同权重：都是同级操作，主次靠颜色区分（发送用强调色），不靠宽度
        buttons.addView(hwButton(getString(R.string.ask_ai_send), accent = true) {
            sendAskQuestion()
        }, btnParams(1f))
        column.addView(buttons)

        // 思考过程：流式时在这里滚动灰色推理文字，答完折叠成一行
        val thinkBox = android.widget.ScrollView(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(110)
            )
            isFillViewport = false
            setPadding(dp(2), dp(8), dp(2), 0)
            // 面板不是满高容器，靠限高兜住，不然几千字推理能把键盘挤出屏幕
            isVerticalScrollBarEnabled = true
        }
        val thinkText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(pal.muted)
            setLineSpacing(dp(2).toFloat(), 1f)
            setOnClickListener { toggleAskPanelThink() }
        }
        thinkBox.addView(thinkText, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        column.addView(thinkBox)
        askPanelThinkBox = thinkBox
        askPanelThink = thinkText

        // 回答区：固定上限 + 内部滚动。正文动辄几千字，裸 TextView 会随内容无限长，
        // 把整个键盘（pane 是 WRAP_CONTENT）顶出屏幕，超出部分没有滚动容器就完全滑不动。
        // 上限按可用键盘高度留一部分，短回答 WRAP_CONTENT 跟着内容走，不留空白。
        val answerBox = android.widget.ScrollView(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            isFillViewport = false
            // 留一条滚动条当视觉提示，用户才知道下面还有内容能滑
            isVerticalScrollBarEnabled = true
            scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
        }
        val answer = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(pal.onSurface)
            setPadding(dp(2), dp(8), dp(2), dp(2))
        }
        answerBox.addView(answer, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        column.addView(answerBox)
        askAnswerBox = answerBox

        val insertRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        insertRow.addView(hwButton(getString(R.string.ask_ai_insert), accent = true) {
            val text = askAnswerText
            if (text.isNotBlank()) {
                val ic = currentInputConnection
                closeAskPanel()
                ic?.commitText(text, 1)
            }
        }, btnParams(1f))
        column.addView(insertRow)

        pane.addView(column)
        askPane = pane
        askInput = question
        askAnswerView = answer
        askInsertRow = insertRow

        val idx = b.kbColumn.indexOfChild(b.keyboardPane)
        b.kbColumn.addView(pane, if (idx >= 0) idx else b.kbColumn.childCount)
    }

    private fun openAskPanel(prefill: String = "") {
        val b = binding ?: return
        val pane = askPane ?: return
        askMode = true
        // 相册选图时面板可能还没建好/已收起，取回寄存在那儿的图
        AiImage.takePending()?.let { onAskImagePicked(it) }
        askInput?.setText(prefill)
        askAnswerText = ""
        askBusy = false
        resetAskThink()
        renderAskImage()
        renderAskPanel()
        renderAskCtx()
        askInput?.requestFocus()
        askInput?.setSelection(prefill.length)
        // 打开面板时光标就落在面板输入框里，上屏目标跟着切过来
        askCursor = true
        askCursorGuardAt = System.currentTimeMillis()
        pane.visibility = View.VISIBLE
        // 键盘要留着：面板自己不能打字，用户还得用下面的键盘输入问题
        RimeEngine.clearComposition()
        refreshCandidates()
    }

    /** 记忆提示行：有上文就显示「已记住前 N 轮 · 点此新对话」，没有就隐藏。 */
    private fun renderAskCtx() {
        val turns = AiMemory.userTurns()
        askCtxView?.apply {
            visibility = if (turns > 0) View.VISIBLE else View.GONE
            if (turns > 0) text = getString(R.string.ask_ai_ctx_active, turns)
        }
    }

    private fun closeAskPanel() {
        askMode = false
        askCursor = false
        askRestorePending = false
        askPendingDraft = null
        askJob?.cancel()
        askBusy = false
        askInput?.setText("")
        askAnswerText = ""
        askAnswerBox?.apply {
            layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            layoutParams = layoutParams
            scrollTo(0, 0)
            visibility = View.GONE
        }
        clearAskImage(silent = true)
        resetAskThink()
        askPane?.visibility = View.GONE
        // 面板里可能留下了未上屏的组合串，收起时一并清掉
        RimeEngine.clearComposition()
        refreshCandidates()
    }

    /** Service 拿不到相册的 onActivityResult，借透明 Activity 中转 */
    private fun startAskImagePick(panel: Boolean) {
        askImageTargetPanel = panel
        if (panel) askPendingDraft = askInput?.text?.toString()
        runCatching {
            startActivity(Intent(this, ImagePickActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }.onFailure { toast(getString(R.string.ask_ai_image_fail)) }
    }

    /** 相册回传图片：返回 true 表示键盘面板已接手 */
    fun onAskImagePicked(dataUrl: String): Boolean {
        askAttachedImage = dataUrl
        renderAskImage()
        if (!askImageTargetPanel) {
            val p = askStreamProvider ?: Prefs.activeProvider()
            if (p != null && p.ready) {
                val q = askStreamQuestion.ifBlank { getString(R.string.ask_ai_image_prompt) }
                startAsk(q, p, resend = true)
            }
        } else {
            // 不管旧面板在不在，都强制回到提问面板：跨 App 选图后输入视图可能被重建
            askRestorePending = true
            val draft = askPendingDraft ?: ""
            askPendingDraft = null
            openAskPanel(draft)
        }
        toast(getString(R.string.ask_ai_image_added))
        return true
    }

    private fun clearAskImage(silent: Boolean = false) {
        askAttachedImage = null
        renderAskImage()
        if (!silent) toast(getString(R.string.ask_ai_image_removed))
    }

    /** 两个提问面板的图片按钮和缩略图共用一份状态 */
    private fun renderAskImage() {
        val has = askAttachedImage != null
        askImageButton?.apply {
            text = getString(R.string.ask_ai_image) + if (has) " ✓" else ""
            setTextColor(if (has) pal.accent else pal.onSurface)
        }
        askStreamImageButton?.apply {
            text = getString(R.string.ask_ai_image) + if (has) " ✓" else " +"
            setTextColor(if (has) pal.accent else pal.onSurface)
        }
        askImagePreviewRow?.visibility = if (has) View.VISIBLE else View.GONE
        if (has) {
            runCatching {
                val bytes = Base64.decode(
                    askAttachedImage.orEmpty().substringAfter(",", ""), Base64.NO_WRAP
                )
                askImagePreview?.setImageBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            }
        } else {
            askImagePreview?.setImageBitmap(null)
        }
    }

    /** 清掉面板版思考区，避免下次打开看到上一次的推理 */
    private fun resetAskThink() {
        askPanelThinkExpanded = false
        askPanelThink?.tag = null
        askPanelThink?.text = ""
        askPanelThinkBox?.visibility = View.GONE
        setAskThinkBoxHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun renderAskPanel() {
        askInput?.hint = getString(R.string.ask_ai_hint)
        val hasAnswer = askAnswerText.isNotBlank()
        // 思考区已经在显示「正在思考…」了，回答区就别再来一条同样的占位
        val thinkShowing = askPanelThinkBox?.visibility == View.VISIBLE
        val showPlaceholder = askBusy && !hasAnswer && !thinkShowing
        val showAnswer = hasAnswer || showPlaceholder
        askAnswerBox?.visibility = if (showAnswer) View.VISIBLE else View.GONE
        askAnswerView?.text = when {
            hasAnswer -> askAnswerText
            showPlaceholder -> getString(R.string.ask_ai_thinking)
            else -> ""
        }
        if (showAnswer) {
            fitAskAnswerBoxHeight()
            if (hasAnswer) followAskAnswerBottom()
        }
        askInsertRow?.visibility = if (hasAnswer && !askBusy) View.VISIBLE else View.GONE
    }

    /**
     * 回答区高度跟内容自适应：短回答 WRAP_CONTENT 不留白，超过上限就限高并交给内部滚动。
     * 上限取屏幕高度的 1/4（钳在 150~280dp），任何机型都不会把键盘撑出屏幕。
     */
    private fun fitAskAnswerBoxHeight() {
        val box = askAnswerBox ?: return
        val tv = askAnswerView ?: return
        box.post {
            if (askAnswerText.isBlank()) {
                // 占位或已清空：高度跟内容走，别留下一次限高的空白
                if (box.layoutParams.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
                    box.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    box.layoutParams = box.layoutParams
                }
                return@post
            }
            val w = box.width - box.paddingLeft - box.paddingRight
            if (w <= 0) return@post
            tv.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val dm = resources.displayMetrics
            val screenDp = dm.heightPixels.toFloat() / dm.density
            val maxPx = dp((screenDp * 0.25f).toInt().coerceIn(150, 280))
            val need = tv.measuredHeight + box.paddingTop + box.paddingBottom
            val target = minOf(need, maxPx)
            if (box.layoutParams.height != target) {
                box.layoutParams.height = target
                box.layoutParams = box.layoutParams
            }
        }
    }

    /** 流式回答变长时贴底；用户已经手动上滑看历史就不抢滚动位置。 */
    private fun followAskAnswerBottom() {
        val box = askAnswerBox ?: return
        box.post {
            val tv = askAnswerView ?: return@post
            val atBottom = box.scrollY + box.height >= tv.height - dp(24)
            if (atBottom) box.fullScroll(View.FOCUS_DOWN)
        }
    }

    /** 往面板输入框的光标处插入文字（支持替换选中内容）。 */
    private fun insertIntoAskInput(text: String) {
        val edit = askInput ?: return
        val editable = edit.text ?: return
        val start = edit.selectionStart.coerceAtLeast(0)
        val end = edit.selectionEnd.coerceAtLeast(0)
        val from = minOf(start, end)
        val to = maxOf(start, end)
        editable.replace(from, to, text)
        edit.setSelection(from + text.length)
        renderAskPanel()
    }

    /** 退格：有选区删选区，否则删光标前一个字符。 */
    private fun deleteFromAskInput() {
        val edit = askInput ?: return
        val editable = edit.text ?: return
        val start = edit.selectionStart.coerceAtLeast(0)
        val end = edit.selectionEnd.coerceAtLeast(0)
        val from = minOf(start, end)
        val to = maxOf(start, end)
        if (from != to) {
            editable.delete(from, to)
            edit.setSelection(from)
        } else if (from > 0) {
            val n = emojiSafeUnitsBefore(editable.subSequence(0, from), 1)
            editable.delete(from - n, from)
            edit.setSelection(from - n)
        }
        renderAskPanel()
    }

    private fun sendAskQuestion() {
        if (askBusy) return
        val image = askAttachedImage
        var q = askInput?.text?.toString()?.trim().orEmpty()
        if (q.isEmpty()) {
            // 只有图片也能问：贴图时文字不是必填
            if (image == null) {
                toast(getString(R.string.hw_empty))
                return
            }
            q = getString(R.string.ask_ai_image_prompt)
        }
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) {
            toast(getString(R.string.voice_need_provider))
            return
        }
        // 有图就换视觉模型；同一个 Key 和 Base URL 不变
        val imageModel = if (image == null) "" else AiClient.visionModel(provider, Prefs.askVisionModel)
        askBusy = true
        askAnswerText = ""
        val showThinking = Prefs.askShowThinking
        // 点发送立刻把思考区亮出来，别让人盯着空面板等
        askPanelThinkExpanded = false
        askPanelThink?.tag = null
        askPanelThink?.text = if (showThinking) getString(R.string.ask_ai_thinking) else ""
        askPanelThinkBox?.visibility = if (showThinking) View.VISIBLE else View.GONE
        setAskThinkBoxHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
        renderAskPanel()

        askJob?.cancel()
        askJob = scope.launch {
            var lastUiAt = 0L
            var lastThink = ""
            // 历史 + 本轮提问一起发：模型看得到上文，才答得懂「他」「那个」这类追问
            // 图片只放进本轮：历史记忆里不存 base64，否则后续每轮都被撑爆
            val turns = AiMemory.snapshot() + AiTurn(
                "user", q, image?.let { listOf(it) } ?: emptyList()
            )
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    AiClient.streamChat(
                        provider,
                        ASK_SYSTEM,
                        turns,
                        maxTokens = 500,
                        temperature = 0.6,
                        thinking = showThinking,
                        imageModel = imageModel
                    ) { think, content ->
                        lastThink = think
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - lastUiAt >= 150) {
                            lastUiAt = now
                            handler.post { renderAskPanelStream(think, content) }
                        }
                    }
                }
            }
            askBusy = false
            val answer = result.getOrNull()
            if (answer.isNullOrBlank()) {
                val msg = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.voice_failed)
                renderAskPanelFinal(lastThink, msg)
                toast(msg)
            } else {
                askAnswerText = answer
                renderAskPanelFinal(lastThink, answer)
                // 成功了才记账：历史里不留失败重试的残句
                AiMemory.add("user", q)
                AiMemory.add("assistant", answer)
                // 输入框让出来，用户接着打字追问；失败时才保留原问题方便重试
                askInput?.setText("")
                clearAskImage(silent = true)
                renderAskCtx()
            }
            renderAskPanel()
        }
    }

    /** 面板版流式中间态：思考文字固定高度滚动跟随，正文实时进回答区 */
    private fun renderAskPanelStream(think: String, content: String) {
        if (think.isNotBlank()) {
            askPanelThinkBox?.visibility = View.VISIBLE
            val tail = if (think.length > 700) "…" + think.takeLast(700) else think
            askPanelThink?.text = getString(R.string.ask_ai_thinking_label) + "\n" + tail
            fitAskThinkBoxHeight()
            askPanelThinkBox?.let { box -> box.post { box.fullScroll(View.FOCUS_DOWN) } }
        }
        if (content.isNotBlank()) askAnswerText = content
        renderAskPanel()
    }

    /** 面板版收尾：思考区折叠成一行，答案定格 */
    private fun renderAskPanelFinal(think: String, answer: String) {
        if (think.isNotBlank()) {
            askPanelThinkExpanded = false
            askPanelThink?.apply {
                tag = think.trim()
                text = getString(R.string.ask_ai_thinking_done) + " · " + getString(R.string.ask_ai_thinking_expand)
            }
            askPanelThinkBox?.visibility = View.VISIBLE
            setAskThinkBoxHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
        } else {
            // 带图提问走视觉模型，通常没有思考文本；发送时的「正在思考…」占位必须收掉
            askPanelThinkExpanded = false
            askPanelThink?.apply {
                tag = null
                text = ""
            }
            askPanelThinkBox?.visibility = View.GONE
        }
        askAnswerText = answer
    }

    private fun setAskThinkBoxHeight(px: Int) {
        askPanelThinkBox?.layoutParams?.let { lp ->
            if (lp.height != px) {
                lp.height = px
                askPanelThinkBox?.layoutParams = lp
            }
        }
    }

    /**
     * 思考区高度按内容自适应，只有超过 [maxPx] 才收住并允许滚动。
     * 固定高度会让短思考下面拖一片空白，正是「展开后中间空一大块」的原因。
     */
    private fun fitAskThinkBoxHeight(maxPx: Int = dp(110)) {
        val box = askPanelThinkBox ?: return
        val tv = askPanelThink ?: return
        box.post {
            val w = box.width - box.paddingLeft - box.paddingRight
            if (w <= 0) return@post
            tv.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val need = tv.measuredHeight + box.paddingTop + box.paddingBottom
            setAskThinkBoxHeight(if (need > maxPx) maxPx else need)
        }
    }

    private fun toggleAskPanelThink() {
        val v = askPanelThink ?: return
        val full = v.tag as? String
        if (full.isNullOrBlank()) return
        askPanelThinkExpanded = !askPanelThinkExpanded
        if (askPanelThinkExpanded) {
            fitAskThinkBoxHeight()
        } else {
            setAskThinkBoxHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        v.text = getString(R.string.ask_ai_thinking_done) +
            if (askPanelThinkExpanded) {
                " · " + getString(R.string.ask_ai_thinking_collapse) + "\n" + full
            } else {
                " · " + getString(R.string.ask_ai_thinking_expand)
            }
    }

    // endregion

    // region 手写

    private fun setupHandwritingPanel(b: ViewKeyboardBinding) {
        val pane = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            visibility = View.GONE
            setBackgroundColor(pal.surface)
        }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val hint = TextView(this).apply {
            text = getString(R.string.hw_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(pal.muted)
            setPadding(dp(12), dp(6), dp(12), dp(2))
        }
        val canvas = HandwritingView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(190)
            ).apply {
                marginStart = dp(12)
                marginEnd = dp(12)
                topMargin = dp(6)
            }
            onStrokesChanged = { }
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), 0)
        }
        buttons.addView(hwButton(getString(R.string.hw_undo)) {
            canvas.undo()
        }, btnParams(1f))
        buttons.addView(hwButton(getString(R.string.hw_clear)) {
            canvas.clear()
        }, btnParams(1f))
        buttons.addView(hwButton(getString(R.string.hw_close)) {
            toggleHandwriting(false)
        }, btnParams(1f))
        buttons.addView(hwButton(getString(R.string.hw_recognize), accent = true) {
            recognizeHandwriting()
        }, btnParams(1f))

        column.addView(hint)
        column.addView(canvas)
        column.addView(buttons)
        pane.addView(column, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ))

        hwPane = pane
        hwView = canvas
        val idx = b.kbColumn.indexOfChild(b.keyboardPane)
        b.kbColumn.addView(pane, if (idx >= 0) idx else b.kbColumn.childCount)
    }

    /** 面板底部按钮的统一布局参数：等分宽度 + 左右 4dp 间距。 */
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
            setTextColor(
                if (accent) pal.onAccent else pal.onSurface
            )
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

    /** 手写按钮要能一眼看出当前在不在手写模式：选中态用强调色胶囊 + 文本「手写中」。 */
    private fun updateHandwritingButton(active: Boolean) {
        val btn = hwButton ?: return
        btn.text = getString(if (active) R.string.hw_entry_active else R.string.hw_entry)
        btn.setTextColor(
            if (active) pal.accent else pal.muted
        )
        btn.background = if (active) SkinDrawables.hwActive(pal) else null
    }

    /**
     * 手写有两条路：百度 OCR（AK/SK），或复用当前智谱通道的 Key 走视觉模型。
     * 百度优先——用户专门配过 AK/SK 就说明他要走那条；没配才用 AI 通道兜底。
     */
    private fun handwritingProvider(): Provider? = Prefs.activeProvider()?.takeIf {
        it.ready && it.apiKey.isNotBlank() &&
            (it.type == ProviderType.ZHIPU || it.baseUrl.contains("bigmodel.cn", ignoreCase = true))
    }

    private fun handwritingReady(): Boolean {
        if (Prefs.handwritingAk.isNotBlank() && Prefs.handwritingSk.isNotBlank()) return true
        if (handwritingProvider() != null) return true
        toast(getString(R.string.hw_need_key))
        openSettings(scrollTo = SETTINGS_ANCHOR_HW)
        return false
    }

    private fun toggleHandwriting(
        show: Boolean = hwPane?.visibility != View.VISIBLE,
        skipConfigCheck: Boolean = false
    ) {
        val b = binding ?: return
        val pane = hwPane ?: return
        if (show && !skipConfigCheck && !handwritingReady()) return
        pane.visibility = if (show) View.VISIBLE else View.GONE
        updateHandwritingButton(show)
        b.keyboardPane.visibility = if (show) View.GONE else View.VISIBLE
        if (show) {
            // 候选栏所在的整层让位给状态行（不再改 visibility：改 visibility 会触发 relayout，
            // 而且候选栏在 SwapHost 里是常驻层，藏掉会留下 alpha 切换状态不一致）
            applyBarSwap(false)
            hwView?.clear()
        } else {
            refreshCandidates()
        }
    }

    private fun recognizeHandwriting() {
        val canvas = hwView ?: return
        if (hwRecognizing) return
        if (canvas.isEmpty()) {
            toast(getString(R.string.hw_empty))
            return
        }
        if (!handwritingReady()) {
            toggleHandwriting(false)
            return
        }
        val baiduReady = Prefs.handwritingAk.isNotBlank() && Prefs.handwritingSk.isNotBlank()
        val ak = Prefs.handwritingAk
        val sk = Prefs.handwritingSk
        val visionProvider = if (baiduReady) null else handwritingProvider()
        hwRecognizing = true
        toast(getString(R.string.hw_recognizing))
        val bitmap = canvas.exportBitmap()
        scope.launch {
            val result = runCatching {
                if (visionProvider != null) ZhipuVisionOcr.recognize(visionProvider, bitmap)
                else BaiduOcr.recognize(ak, sk, bitmap)
            }
            hwRecognizing = false
            result.onSuccess { text ->
                if (text.isBlank()) {
                    toast(getString(R.string.hw_failed, "没识别出文字"))
                    return@onSuccess
                }
                commit(text)
                canvas.clear()
                toggleHandwriting(false)
            }.onFailure { e ->
                Diag.e("handwriting failed", e)
                toast(getString(R.string.hw_failed, e.message ?: "未知错误"))
            }
        }
    }

    // endregion

    // region 候选栏

    private fun setupCandidateBar(b: ViewKeyboardBinding) {
        // 换肤 / 系统切深浅色都会整块重建输入视图，候选 chip 池必须先清空，
        // 否则池里的 TextView 还挂在上一棵树的 candidateRow 上（详见 resetChipPool）。
        resetChipPool()
        // 候选栏 = 两行：上行是用户敲出来的编码，下行是对应的候选 + 翻页/展开。
        //
        // 为什么是两行：用户要一眼看清「我敲的是什么码、对应哪些候选」，挤成一行时
        // 编码和候选互相抢宽度，长编码直接把候选挤没了。
        // 但整块高度被状态区钉死（提示行 ≈24dp + 模型行 24dp = 48dp）——
        // 高度一旦随内容变，输入法窗口就会 resize，那是掉帧的主要来源。
        // 所以两行只能压进 48dp：编码 16dp + 候选 32dp，候选字号相应缩到 15sp。
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            // 上下不要 padding：16 + 32 = 48 正好等于容器高度，多 1dp 就会把候选行裁掉
            setPadding(dp(12), 0, dp(6), 0)
            // 尺寸由 SwapHost.onMeasure 精确指定（永远等于状态层高度），这里给 MATCH_PARENT 即可。
            // 候选栏自己不再持有「高度」，也就没有可以被改写的 layoutParams.height。
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            // 注意：这里刻意不设 GONE。候选栏从头到尾都在树上、永远可见，
            // 空闲时只是 alpha = 0 被状态层盖住。切层时零 relayout 的关键就在这里。
        }
        // ── 第 1 行：编码 ───────────────────────────────────────────────
        // 外面套一个固定 16dp 的容器：preeditView 自己仍按 GONE / VISIBLE 切（原有逻辑不动），
        // 但整行高度不跟着变，于是候选行的纵向位置在整个打字过程中完全不动，不会跳。
        val preeditRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(16)
            )
        }
        preeditView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(pal.muted)
            maxLines = 1
            // 编码从左边开始敲，超长截断时保留右端（最新那个键）
            ellipsize = TextUtils.TruncateAt.START
            // 不加 maxWidth：这一行是整条独占的（342dp），宽松到能放下 28 个 12sp 汉字宽度。
            // 旧单行布局留的 maxWidth=120dp 会让 `nihaoshijie` 只显示成「…o sang chan che」，
            // 长按删除提示「提示：长按删除键可一次清空输入框」也会被砍掉最关键的前半句。
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(4), 0)
            visibility = View.GONE
        }
        preeditRow.addView(
            preeditView,
            // 宽度铺满整行：TextView 自己有 ellipsize=START，超长会自然从头部截断
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        bar.addView(preeditRow)
        // ── 第 2 行：候选横滚 + 翻页/展开 ───────────────────────────────
        val candidateRowHost = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(candidateRowHeightDp)
            )
        }
        candidateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(candidateRowHeightDp)
            )
        }
        // 候选按内容宽度排，放不下就横向滚动。
        // 等分几份会把整句候选裁成两个字，看着是「今天」，点下去上屏一整句。
        val scroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                0,
                dp(candidateRowHeightDp),
                1f
            )
        }
        scroll.addView(candidateRow)
        candidateScroll = scroll
        candidateRowHost.addView(scroll)
        val rowWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(candidateRowHeightDp)
            )
        }
        // 撤销不再挂在候选栏：上屏后没有候选时它会独占一行，
        // 让候选区看起来「留了一行空白」，改到编辑工具面板里
        prevPageBtn = pageButton("‹") {
            if (RimeEngine.pagePrev()) refreshCandidates(pageTurn = true, forward = false)
        }
        nextPageBtn = pageButton("›") {
            if (RimeEngine.pageNext()) refreshCandidates(pageTurn = true, forward = true)
        }
        rowWrap.addView(prevPageBtn)
        rowWrap.addView(nextPageBtn)
        // 候选多的时候给一个「展开」，把键盘区域铺成候选网格
        val gridBtn = pageButton("⌄") { showCandidateGrid() }.apply { visibility = View.GONE }
        rowWrap.addView(gridBtn)
        gridBtnRef = gridBtn
        pageRow = rowWrap
        candidateRowHost.addView(rowWrap)
        bar.addView(candidateRowHost)
        candidateBar = bar
        // 先把候选格建好：第一次组合的那一帧不再现场 new TextView，见 prewarmChips 注释
        candidateRow?.let { prewarmChips(it, 10) }

        // ── 装配 SwapHost：状态层（第 0 层）+ 候选层（第 1 层） ─────────
        // 把 hintRow / modelRow 从 statusBar 里摘出来，装进一个纵向容器当状态层。
        // 摘的是 View 对象本身、id 没变、树也还是同一棵（statusBar 的后代），
        // 所以 ViewBinding 的 b.hintRow / b.modelRow 引用继续有效，不用改任何调用点。
        val stateLayer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            // 容器自己不吃点击，交给子 View（accText 的单击/长按要照常工作）
            isClickable = false
            isFocusable = false
        }
        val hintIndex = b.statusBar.indexOfChild(b.hintRow)
        if (b.hintRow.parent === b.statusBar) b.statusBar.removeView(b.hintRow)
        if (b.modelRow.parent === b.statusBar) b.statusBar.removeView(b.modelRow)
        stateLayer.addView(
            b.hintRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        stateLayer.addView(
            b.modelRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val host = SwapHost(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        // 第 0 层：状态层，wrap_content —— 它的自然高度就是 SwapHost 的高度
        host.addView(
            stateLayer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        // 第 1 层：候选栏，match_parent —— 高度被 onMeasure 强制成第 0 层的高度
        host.addView(
            bar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        // 插回 statusBar 里 hintRow 原来的位置（updateBar 之后、actionRow 之前），
        // 这样顶部三行的视觉顺序保持不变。
        val insertAt = when {
            hintIndex < 0 -> b.statusBar.childCount
            hintIndex > b.statusBar.childCount -> b.statusBar.childCount
            else -> hintIndex
        }
        b.statusBar.addView(
            host,
            insertAt,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        swapHost = host
        // 新建的视图里状态区是可见的，标记跟着复位，否则下一次 applyBarSwap 会以为已经换过了。
        // 顺手把两层 alpha 对齐一次：状态层 1、候选层 0。
        barSwapActive = false
        host.showLayer(0)
    }


    private fun refreshCandidates(pageTurn: Boolean = false, forward: Boolean = true) {
        // 打点包一层：内部有 6 个 return，逐个加 mark 容易漏，这里用 wrapper 保证覆盖全部分支。
        val tAll = System.nanoTime()
        refreshCandidatesInner(pageTurn, forward)
        Perf.mark("ui.refresh", tAll)
    }

    private fun refreshCandidatesInner(pageTurn: Boolean, forward: Boolean) {
        val bar = candidateBar ?: return
        val row = candidateRow ?: return
        val preedit = preeditView ?: return
        // 默认不露「展开」，只有拼音候选多的时候才在下面那个分支里打开
        gridBtnRef?.visibility = View.GONE

        // 整条候选栏只读一次引擎快照：preedit + 当前页候选 + 页码。
        // 原来这里 isComposing()、composition() 各读一遍，onText 里的诊断日志再读两遍，
        // 一次按键要过 5~6 次 JNI（每次都把整页候选连同注释序列化回来），
        // 快速连打时主线程就被这些重复读取堵住了，手感就是「卡一下」。
        val tCtx = System.nanoTime()
        val comp = if (RimeEngine.isReady) RimeEngine.composition() else null
        val composing = comp != null && comp.preedit.isNotEmpty()
        Perf.mark("rime.ctx", tCtx)

        // 组合开始/结束时左下角要在 ⇧ 和 ; 之间切换：只改这一格，不重建键盘。
        // 重建会把正在按的键连同触屏目标一起拆掉，快速连打时就会出现「按键了没反应」。
        val wantSemi = keyboardVisible && chinese && !shift && composing
        if (wantSemi != semiSlotActive) {
            semiSlotActive = wantSemi
            updateSemiSlot()
        }

        if (!keyboardVisible || !chinese) {
            applyBarSwap(false)
            return
        }
        if (!RimeEngine.isReady) {
            // 词库部署期间候选区不能空着：空着用户只会以为键盘坏了。
            // 有攒下的键就显示编码，没有就明说在部署/失败，给出重试入口。
            val preparing = RimeEngine.state == RimeEngine.State.PREPARING
            updatePageButtons(0, true, hasCandidates = false)
            preedit.text = when {
                pendingKeys.isNotEmpty() -> pendingKeys.toString()
                preparing -> getString(R.string.rime_preparing)
                else -> getString(R.string.rime_failed)
            }
            preedit.visibility = View.VISIBLE
            clearChips(row)
            if (!preparing) {
                row.addView(voiceFixChip(getString(R.string.rime_retry), true) {
                    RimeEngine.prepareAsync(this) { ok ->
                        if (ok) flushPendingKeys()
                        refreshCandidates()
                    }
                    refreshCandidates()
                })
            }
            layoutCandidateBar(bar, preedit, row)
            return
        }

        // 长按删除提示：短暂占用编码行，优先级最高
        if (clearHintPending) {
            updatePageButtons(0, true, hasCandidates = false)
            preedit.text = getString(R.string.hint_long_press_delete)
            preedit.visibility = View.VISIBLE
            clearChips(row)
            layoutCandidateBar(bar, preedit, row)
            return
        }

        // 录音 / 识别中：编码行让给语音状态提示。
        // 但「⚠ 失败提示」不能挡住打字：用户看到失败后大概率立刻改打字，
        // 此时只要已经有组合串/待上屏键/联想，就优先显示真实候选。
        val vs = voiceStatus
        val failureHint = vs != null && vs.startsWith("⚠")
        val userTyping = composing || pendingKeys.isNotEmpty() || predictList.isNotEmpty()
        if (vs != null && !(failureHint && userTyping)) {
            updatePageButtons(0, true, hasCandidates = false)
            preedit.text = vs
            preedit.visibility = View.VISIBLE
            clearChips(row)
            layoutCandidateBar(bar, preedit, row)
            return
        }

        // AI 纠错建议：不自动改写，把修正版和「保留原文」并排放，用户点一下才生效
        val fix = voiceFix
        if (fix != null && comp?.preedit.isNullOrEmpty()) {
            applyBarSwap(true)
            updatePageButtons(0, true, hasCandidates = false)
            preedit.text = getString(R.string.voice_fix_hint)
            preedit.visibility = View.VISIBLE
            clearChips(row)
            row.addView(
                voiceFixChip(
                    fix.take(14) + if (fix.length > 14) "…" else "",
                    true
                ) { applyVoiceFix(fix) }
            )
            row.addView(
                voiceFixChip(getString(R.string.voice_fix_keep), false) {
                    voiceFix = null
                    refreshCandidates()
                }
            )
            return
        }

        if (composing && comp != null) {
            // 输入中：显示当前页候选（含翻页后的页），清掉联想
            val raw = comp.candidates
            // 同编码下用户上次点过的词提到最前；pageIndex 不动，点击仍然选得准。
            // 记忆 key 用原始按键串，不用 preedit（preedit 会插音节分隔，不同方案还不一样）
            val tRaw = System.nanoTime()
            val pickCode = RimeEngine.rawInput()
            Perf.mark("ui.raw", tRaw)
            val tOrder = System.nanoTime()
            val list = orderCandidates(raw, pickCode)
            Perf.mark("ui.order", tOrder)
            updatePageButtons(comp.pageNumber, comp.isLastPage, list.isNotEmpty())
            if (list.isEmpty()) {
                // 非法拼音（比如连打错键）也要把组合串显示出来，否则用户以为键盘没反应
                preedit.text = if (layout == Prefs.LAYOUT_QWERTY) comp.preedit else ""
                preedit.visibility = View.VISIBLE
                clearChips(row)
                layoutCandidateBar(bar, preedit, row)
                return
            }
            // 九宫格输入的是数字码，显示 6464 对用户没意义；
            // 用候选反推拼音（数字码吻合才显示），推不出来也要显示原始数字码，
            // 绝不留空——否则用户敲了一串键，编码行却是空的，以为输入丢了。
            val code = if (layout != Prefs.LAYOUT_QWERTY) {
                // 首个候选往往是单词/组句，拼音未必覆盖整串数字码，反推会失败；
                // 挨个试本页候选（都用 Rime 原始候选，不用重排后的），取第一个能
                // 完整吻合的；全都推不出来就退回数字码，保证编码行始终有东西。
                val guessed = raw.firstNotNullOfOrNull { PinyinGuess.guess(this, it.text, comp.preedit) }
                guessed ?: comp.preedit.replace(" ", "")
            } else {
                comp.preedit
            }
            if (preedit.text.toString() != code) preedit.text = code
            preedit.visibility = View.VISIBLE
            // 自定义短语优先占位：命中编码就排在最前面，一点即上屏
            val specs = ArrayList<ChipSpec>(12)
            PhraseStore.match(comp.preedit).forEach { p ->
                specs.add(ChipSpec(p.text, -1, CHIP_PHRASE))
            }
            // 顶行只放前 8 个：每页已放大到 30，全塞进来就变成一条无尽长条
            val head = list.take(8)
            head.forEach { item ->
                // 用 pageIndex 而不是循环序号：候选已被过滤掉空槽，序号会对不上
                specs.add(ChipSpec(item.text, item.pageIndex, CHIP_CANDIDATE, pickCode))
            }
            bindChips(row, specs)
            // 还有更多候选时露出「展开」，点开是铺满键盘的网格
            gridBtnRef?.visibility = if (list.size > head.size) View.VISIBLE else View.GONE
            candidateScroll?.visibility = View.VISIBLE
            if (pageTurn) {
                // 新一页从头看，再按翻页方向给一点位移，避免硬切
                candidateScroll?.scrollTo(0, 0)
                animatePageTurn(row, forward)
            }
            layoutCandidateBar(bar, preedit, row)
        } else if (predictList.isNotEmpty()) {
            updatePageButtons(0, true, false)
            // 上屏后：显示下文联想
            preedit.visibility = View.GONE
            bindChips(row, predictList.mapIndexed { index, word ->
                ChipSpec(word, index, CHIP_PREDICT)
            })
            layoutCandidateBar(bar, preedit, row)
        } else {
            updatePageButtons(0, true, false)
            // 没有候选、没有联想就没东西可显示：整条收起，
            // 不能只隐藏候选文字，否则会留下空白行
            preedit.visibility = View.GONE
            bindChips(row, emptyList())
            layoutCandidateBar(bar, preedit, row)
        }
    }

    /**
     * 候选栏和状态区（提示行 + 模型行）互换位置。
     *
     * 要同时满足两件事：空闲时候选栏收起来不占地方，打字时又不能让输入法窗口变高变矮。
     * 输入法窗口的高度就是内容高度，候选栏只要「多占一块」，窗口就会 resize；
     * 实测每打一个词两次 resize 能把掉帧率顶到 48%（手感就是卡一下）。
     *
     * ### 为什么是 alpha 而不是 visibility（踩过的坑）
     *
     * 上一版用 `visibility` 互换：显示时把候选栏高度设成那两行的实测高度、两行设 GONE，
     * 收起时反过来。逻辑上净高度是 0，窗口高度也确实不变，但**每次切换都是一次完整的
     * requestLayout + measure + layout**：GONE 的子 View 要从 LinearLayout 里剔除、
     * 候选栏的 layoutParams.height 还要重新赋值，于是整棵键盘树（一百多个按键 View）
     * 被重新量一遍。实测空闲↔组合切换仍有 12.5% 掉帧，快速连打时主线程追不上输入节奏。
     *
     * 现在两层永久叠在 [SwapHost] 里、尺寸完全一致，切换只写两个 `alpha` 字段：
     * setAlpha 不触发 requestLayout，alpha=0 的子树在渲染层直接被跳过。
     * 高度由状态层的自然高度决定，键盘创建时就定死，之后**整棵键盘树不再重新量**，
     * 窗口高度在「空闲」和「打字」之间恒定。
     *
     * 语义与旧版完全一致：showBar = true 显示候选栏，false 显示状态区。
     */
    private fun applyBarSwap(showBar: Boolean) {
        val host = swapHost ?: return
        // 不改 visibility、不改高度、不改 layoutParams——只切 alpha。
        // 同值重复调用也照常走一遍，成本是两个 float 比较，比判断状态更省心。
        host.showLayer(if (showBar) 1 else 0)
        barSwapActive = showBar
    }

    /**
     * 统一决定候选栏的占位。
     *
     * 有编码/候选/联想时才显示，且通过 [applyBarSwap] 顶掉状态区，
     * 保证输入法窗口高度在「空闲」和「打字」之间不变。
     */
    private fun layoutCandidateBar(bar: LinearLayout, preedit: TextView, row: LinearLayout) {
        val tLayout = System.nanoTime()
        val hasPreedit = preedit.visibility == View.VISIBLE && preedit.text.isNotBlank()
        // chip 是复用的，用不到的会置 GONE，所以不能只看 childCount
        val hasCandidates = (0 until row.childCount)
            .any { row.getChildAt(it).visibility == View.VISIBLE }
        val buttons = pageRow
        val hasButtons = buttons != null && (0 until buttons.childCount)
            .any { buttons.getChildAt(it).visibility == View.VISIBLE }

        preedit.visibility = if (hasPreedit) View.VISIBLE else View.GONE
        candidateScroll?.visibility = View.VISIBLE
        buttons?.visibility = if (hasButtons) View.VISIBLE else View.GONE
        applyBarSwap(keyboardVisible && chinese && (hasPreedit || hasCandidates || hasButtons))
        Perf.mark("ui.layout", tLayout)
    }

    /** 只有真的有上一页/下一页才显示箭头，避免按了没反应。 */
    /**
     * 翻页过渡：淡入 + 沿翻页方向小位移 + 轻微放大。
     * 时长压到 150ms，跟手不拖沓；用减速曲线收尾更自然。
     */
    private fun animatePageTurn(row: LinearLayout, forward: Boolean) {
        row.animate().cancel()
        row.alpha = 0f
        row.translationX = dp(if (forward) 12 else -12).toFloat()
        row.scaleX = 0.97f
        row.animate()
            .alpha(1f)
            .translationX(0f)
            .scaleX(1f)
            .setDuration(150)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
    }

    private fun updatePageButtons(page: Int, isLastPage: Boolean, hasCandidates: Boolean) {
        prevPageBtn?.visibility = if (hasCandidates && page > 0) View.VISIBLE else View.GONE
        nextPageBtn?.visibility = if (hasCandidates && !isLastPage) View.VISIBLE else View.GONE
        // 光标键已挪到编辑工具面板：候选栏这一行要留给候选本身
    }

    /** 纠错候选专用 chip：主选项用强调色，保留原文用次要色 */
    private fun voiceFixChip(label: String, accent: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(ContextCompat.getColor(this@AiImeService, if (accent) R.color.accent else R.color.muted))
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), 0, dp(12), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply { minimumWidth = dp(56) }
            isClickable = true
            setOnClickListener { onClick() }
        }

    // region 候选 chip 复用

    /**
     * 一个候选格的内容。点击行为完全由它决定，视图只负责显示，
     * 这样同一批 View 可以在不同按键之间反复用。
     */
    private data class ChipSpec(
        val text: String,
        val index: Int,
        val kind: Int,
        val code: String = ""
    )

    private val chipPool = ArrayList<TextView>()

    /**
     * 候选 chip 池清空。
     *
     * 池子是 Service 的成员变量，跨「输入视图重建」存活；而重建时（换肤、系统切深浅色）
     * candidateRow 是一棵全新的 LinearLayout，池里的 TextView 却还挂在旧 row 上，
     * parent 不是 null。于是 bindChips 的「parent == null 才挂回新行」判断不成立，
     * 新行一个子 View 都没有 —— 表现就是「切完深色，编码行还在、候选区整条空白」。
     *
     * 而且就算硬挂回去也不对：chip 的文字色是建池那一刻按当时的皮肤取的，
     * 深色下仍是浅色模式的深色字，落在深色底上照样看不见。
     * 所以这里直接清池，让新行用当前配色重建一遍。
     */
    private fun resetChipPool() {
        chipPool.forEach { tv -> (tv.parent as? ViewGroup)?.removeView(tv) }
        chipPool.clear()
    }

    /**
     * 候选 chip 池预热。
     *
     * 池子平时是按需扩容的（见 [bindChips] 里的 while 循环），于是「空闲 → 第一次组合」
     * 那一帧要现场 new 8 个 TextView：每个都要查回退字体、设字号/内边距/点击监听，
     * 还要换一次 CJK 字体。实测这一次必然掉一帧（1/43 ≈ 2.3%），正好卡在用户按下第一个键的时刻。
     *
     * 改在键盘创建时先把格子建好（GONE 不占位、不测量文字），打字路径上就只剩「改文字」。
     * 预热时顺手把样式和 tag 一起置成普通候选，这样第一次真实绑定不会因为 tag 为空
     * 再走一遍 [styleChip]（查字体、画背景都是钱）。
     */
    private fun prewarmChips(row: LinearLayout, count: Int) {
        while (chipPool.size < count) {
            val tv = TextView(this)
            tv.setOnClickListener { v ->
                val spec = v.tag as? ChipSpec ?: return@setOnClickListener
                onChipClick(spec, v)
            }
            styleChip(tv, CHIP_CANDIDATE)
            // 占位标签：内容为空，真实绑定时只会走「改文本」这一条最便宜的分支
            tv.tag = ChipSpec("", -1, CHIP_CANDIDATE)
            tv.visibility = View.GONE
            chipPool.add(tv)
            row.addView(tv)
        }
    }

    /**
     * 把候选栏内容刷成 [specs]。
     *
     * 原来每次按键都 removeAllViews() 再新建 8 个 TextView（每个都要设回退字体、
     * 字号、内边距、点击监听），整行重新 measure/layout。实测一次刷新 5~12ms，
     * 快速连打（比如双拼「m;」）时就是肉眼可见的掉帧。
     * 改成复用后，只有文本或类型真的变了才动 View。
     */
    private fun bindChips(row: LinearLayout, specs: List<ChipSpec>) {
        val tBind = System.nanoTime()
        // 冷路径（重试 / 纠错提示）塞进去的是一次性 View，先清掉非池成员
        for (i in row.childCount - 1 downTo 0) {
            val child = row.getChildAt(i)
            if (chipPool.none { it === child }) row.removeViewAt(i)
        }
        // 池子里的 View 要挂到本行：不是本行的先从旧容器摘下来
        //（一个 View 只能有一个父容器，直接 addView 会抛 "already has a parent"）
        chipPool.forEach { tv ->
            if (tv.parent !== row) {
                (tv.parent as? ViewGroup)?.removeView(tv)
                row.addView(tv)
            }
        }
        while (chipPool.size < specs.size) {
            val tv = TextView(this)
            tv.setOnClickListener { v ->
                val spec = v.tag as? ChipSpec ?: return@setOnClickListener
                onChipClick(spec, v)
            }
            chipPool.add(tv)
            row.addView(tv)
        }
        specs.forEachIndexed { i, spec ->
            val tv = chipPool[i]
            val prev = tv.tag as? ChipSpec
            if (prev == null || prev.kind != spec.kind) styleChip(tv, spec.kind)
            if (prev?.text != spec.text) tv.text = spec.text
            tv.tag = spec
            if (tv.visibility != View.VISIBLE) tv.visibility = View.VISIBLE
        }
        // 这次用不到的格子藏起来（GONE 不占位，也不用销毁重建）
        for (i in specs.size until chipPool.size) {
            val tv = chipPool[i]
            if (tv.visibility != View.GONE) tv.visibility = View.GONE
        }
        Perf.mark("ui.chips", tBind)
    }

    /** 冷路径（部署失败/纠错/空态）用一次性 View，先把复用池摘下来再清空。 */
    private fun clearChips(row: LinearLayout) {
        chipPool.forEach { tv -> if (tv.parent === row) row.removeView(tv) }
        row.removeAllViews()
    }

    private fun styleChip(tv: TextView, kind: Int) {
        val phrase = kind == CHIP_PHRASE
        CjkFont.get(this)?.let { tv.typeface = it }
        if (phrase) {
            // 短语候选比普通候选短小，字号跟着整体缩小一档，避免在 32dp 行里顶到边
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            tv.setTextColor(pal.accent)
            tv.background = SkinDrawables.pillSoft(pal)
            tv.setPadding(dp(10), dp(4), dp(10), dp(4))
            tv.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
        } else {
            // 候选行高度从 34dp 收到 32dp（要跟编码行一起塞进 48dp），
            // 字号跟着 18sp → 15sp：15sp 在 32dp 里上下各留约 4dp，点按面积没缩水多少，
            // 但同样宽度能多塞一个半候选，长候选（整句）也不容易被裁。
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            tv.setTextColor(pal.onSurface)
            tv.background = null
            // 左右留白 + 最小宽度决定相邻候选的间距，收紧到 6dp/28dp
            tv.setPadding(dp(6), 0, dp(6), 0)
            // 按内容宽度排，长候选（整句）也完整显示，不再被等分挤压
            tv.minimumWidth = dp(28)
            tv.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        tv.gravity = Gravity.CENTER
        tv.maxLines = 1
        tv.isClickable = true
    }

    private fun onChipClick(spec: ChipSpec, v: View) {
        tapFeedback(v)
        when (spec.kind) {
            // 联想候选直接上屏；习惯记录统一在 commit 里做，避免同一次选择计两次
            CHIP_PREDICT -> commit(spec.text)
            CHIP_PHRASE -> {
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
     * 把「同一编码下用户选过的词」提到候选最前面。
     *
     * 只在当前页内重排，candidate.pageIndex 原样保留：上屏还是按 Rime 的原始下标选，
     * 顺序变了也不会点错字。
     */
    private fun orderCandidates(
        list: List<RimeEngine.Candidate>,
        code: String
    ): List<RimeEngine.Candidate> {
        if (list.size < 2 || code.isBlank()) return list
        val picks = CandidateMemory.picks(RimeEngine.currentSchema(), code, list.size)
        if (picks.isEmpty()) return list
        val rest = list.toMutableList()
        val out = ArrayList<RimeEngine.Candidate>(list.size)
        picks.forEach { word ->
            // 按文本找，不按下标：记忆里的词可能已经不在原来的位置
            val i = rest.indexOfFirst { it.text == word }
            if (i >= 0) out.add(rest.removeAt(i))
        }
        if (out.isEmpty()) return list
        out.addAll(rest)
        return out
    }

    /** 记住「编码 [code] 下选了 [word]」，下次同编码它排第一。 */
    private fun rememberPick(code: String, word: String) {
        if (code.isBlank() || word.isBlank()) return
        CandidateMemory.remember(RimeEngine.currentSchema(), code, word)
    }

    private fun pageButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(pal.muted)
        gravity = Gravity.CENTER
        setPadding(dp(6), 0, dp(6), 0)
        layoutParams = LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.MATCH_PARENT)
        isClickable = true
        setOnClickListener {
            tapFeedback(it)
            onClick()
        }
    }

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
        // 气泡居中在按钮下方；贴边时夹回来，别让圆角被裁
        val anchorCenter = anchor.left + anchor.width / 2
        val x = (anchorCenter - w / 2).coerceIn(margin, (hostW - w - margin).coerceAtLeast(margin))
        hint.translationX = x.toFloat()
        hint.translationY = (b.actionRow.bottom + dp(2)).toFloat()
        // 小三角始终指向按钮中心；气泡被挤到边上时三角跟着平移
        val caretW = dp(10)
        b.toolsHintCaret.translationX =
            (anchorCenter - x - caretW / 2 - (w - caretW) / 2).toFloat()
        Prefs.toolsHintSeen = true
        Diag.d("tools hint x=$x y=${b.actionRow.bottom} w=$w h=${hint.measuredHeight}")
        handler.postDelayed({ hideToolsHint(b) }, 6000)
    }

    private fun hideToolsHint(b: ViewKeyboardBinding) {
        if (b.toolsHint.visibility != View.VISIBLE) return
        b.toolsHint.visibility = View.GONE
    }

    /**
     * 工具面板里的按钮统一走这里：面板不收，动作就地作用于宿主输入框。
     *
     * 以前是「先关面板、等 350ms 再执行」，防止个别 App 在输入法窗口变形后重建
     * InputConnection 导致 commitText 打空。实测面板开着时连接一直是活的，所以改成
     * 就地执行；只有连接真的没了（切了 App / 输入框被移除）才退回老做法兜底。
     *
     * @param refresh 动作会改变面板内容（如撤销按钮用完即失效）时重画面板
     */
    private fun runInPanel(refresh: Boolean = false, action: () -> Unit) {
        if (currentInputConnection == null) {
            closePanel()
            handler.postDelayed(action, 350)
            return
        }
        action()
        if (refresh && binding?.panel?.visibility == View.VISIBLE) showEditTools()
    }

    /** 编辑工具栏：问 AI / 全选 / 复制 / 粘贴 / 清空 */
    private fun showEditTools() {
        val b = binding ?: return
        openPanel(b, getString(R.string.tools_title), fitContent = true)

        // 问一下 AI 放最上面：这是最常用的一项，不该让人往下翻
        val askRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        askRow.addView(toolButton(getString(R.string.ask_ai_entry)) {
            // 点击：在键盘内部开一个输入框，问题在这里打，与宿主输入框无关。
            // 宿主框里若选中了文字，顺手带过去当问题，省一次复制粘贴。
            val sel = hostSelectedText().trim()
            // 目标页面本身是「提问面板 + 键盘」，必须让键盘区回来，所以这里照旧先收掉工具面板
            closePanel()
            handler.postDelayed({ openAskPanel(sel) }, 350)
        }.apply {
            // 长按：不打开输入框，直接拿宿主输入框里的内容提问（流式回答面板）
            setOnLongClickListener {
                // 回答面板自己就是一块面板，直接换成它，不用先退回键盘
                showAskAi()
                true
            }
        })
        b.panelContent.addView(askRow)
        b.panelContent.addView(
            panelText(getString(R.string.ask_ai_howto), pal.muted, 11f)
                .apply { setPadding(dp(4), dp(6), dp(4), 0) }
        )

        b.panelContent.addView(
            panelText(getString(R.string.tools_section_basic), pal.muted, 11f)
                .apply { setPadding(0, dp(14), 0, dp(6)) }
        )
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        // 全部按钮都留在面板里执行：面板每秒都在用，一点就弹回键盘等于把人往外赶。
        // 光标键尤其明显——连按三下就得重开三次面板。
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            getString(R.string.tools_select_all) to { selectAllText() },
            getString(R.string.tools_copy) to { copySelection() },
            getString(R.string.tools_paste) to { pasteFromClipboard() },
            getString(R.string.tools_clear) to { clearAllText() },
            // 光标左右移：原来挂在候选栏里，候选栏改成单行后位置让给了候选本身。
            // 用两字文字而不是箭头：等分布的键一格约 57dp，四字会折行，箭头又看不出是干什么的。
            getString(R.string.tools_cursor_left) to { moveCursor(-1) },
            getString(R.string.tools_cursor_right) to { moveCursor(1) }
        )
        // 撤销上屏：3 秒内有效，过期就不列出来，免得点了没反应
        if (canUndoNow()) {
            actions.add(getString(R.string.tools_undo) to { undoLastCommit() })
        }
        actions.forEach { (label, action) ->
            row.addView(toolButton(label) {
                // 撤销点完这一项就该消失，所以事后整块重画；其余动作直接就地执行
                runInPanel(refresh = label == getString(R.string.tools_undo), action = action)
            })
        }
        b.panelContent.addView(row)

        // AI 改写：作用于选中文字，没选中就作用于整段
        b.panelContent.addView(
            panelText(getString(R.string.ai_rewrite_title), pal.muted, 11f)
                .apply { setPadding(0, dp(14), 0, dp(6)) }
        )
        val aiRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        listOf(
            getString(R.string.ai_polish) to getString(R.string.ai_ask_polish),
            getString(R.string.ai_shorten) to getString(R.string.ai_ask_shorten),
            getString(R.string.ai_expand) to getString(R.string.ai_ask_expand),
            getString(R.string.ai_formal) to getString(R.string.ai_ask_formal)
        ).forEach { (label, ask) ->
            aiRow.addView(toolButton(label) {
                // 留在面板里改：改完直接替换宿主输入框的文字，面板不闪
                runInPanel { aiRewrite(ask) }
            })
        }
        b.panelContent.addView(aiRow)
        // 剪贴板不在这里重复放：工具栏已有独立图标入口
        b.panelContent.addView(
            panelText(getString(R.string.tools_footer_hint), pal.muted, 11f)
                .apply { setPadding(dp(4), dp(18), dp(4), dp(4)) }
        )
    }

    /**
     * 剪贴板面板：最近复制的内容按时间倒序排列。
     *
     * 点击直接粘贴到输入框，长按弹菜单（置顶 / 删除）。
     * 和编辑工具面板一样，粘贴前要先关面板——面板显示期间输入法失焦，
     * commitText 会打到空气上。
     */
    private fun showClipPanel() {
        val b = binding ?: return
        openPanel(b, getString(R.string.clip_title))

        val items = ClipHistory.allItems()
        if (items.isEmpty()) {
            b.panelContent.addView(
                panelText(getString(R.string.clip_empty), pal.onSurface, 13f)
                    .apply { setPadding(0, dp(12), 0, dp(4)) }
            )
            b.panelContent.addView(
                panelText(getString(R.string.clip_empty_sub), pal.muted, 11.5f)
            )
            return
        }

        // 顶部操作行：左侧条数提示，右侧「清空」小按钮，两者留出间距
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        topRow.addView(
            panelText(getString(R.string.clip_count_hint, items.size), pal.muted, 11f),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        // 清空按钮不用 toolButton：那是等分铺满的键盘键，塞在行尾会跟左侧文字贴死，
        // 也会和下面的内容卡片挤在一起。这里用自适应宽度的小按钮，并留出左右间距。
        topRow.addView(
            TextView(this).apply {
                text = getString(R.string.clip_clear_unpinned)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(pal.muted)
                background = SkinDrawables.key(pal)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(12) }
                setOnClickListener {
                    tapFeedback(it)
                    ClipHistory.clearUnpinned()
                    showClipPanel()
                }
            }
        )
        b.panelContent.addView(topRow)

        items.forEach { item ->
            b.panelContent.addView(clipCard(item))
        }
    }

    /** 时间戳转「刚刚 / N 分钟前 / N 小时前」 */
    private fun clipAge(at: Long): String {
        val min = (System.currentTimeMillis() - at) / 60000
        return when {
            min < 1 -> getString(R.string.clip_just_now)
            min < 60 -> getString(R.string.clip_minutes_ago, min.toInt())
            min < 60 * 24 -> getString(R.string.clip_hours_ago, (min / 60).toInt())
            else -> {
                val d = java.util.Date(at)
                java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()).format(d)
            }
        }
    }

    private fun clipCard(item: ClipItem): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_key)
            setPadding(dp(12), dp(9), dp(12), dp(8))
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(5) }
        }
        card.addView(TextView(this).apply {
            text = item.text.replace("\n", " ").let {
                if (it.length > 80) it.take(80) + "…" else it
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(this@AiImeService, R.color.on_surface))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        val meta = TextView(this).apply {
            text = if (item.pinned) "★ ${clipAge(item.at)}" else clipAge(item.at)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(ContextCompat.getColor(
                this@AiImeService,
                if (item.pinned) R.color.accent else R.color.muted
            ))
            setPadding(0, dp(3), 0, 0)
        }
        card.addView(meta)

        card.setOnClickListener { v ->
            tapFeedback(v)
            closePanel()
            handler.postDelayed({
                currentInputConnection?.commitText(item.text, 1)
                toast(getString(R.string.clip_pasted))
            }, 350)
        }
        card.setOnLongClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showPanelDialog(
                getString(R.string.clip_title),
                item.text.replace("\n", " ").take(50),
                listOf(
                    getString(if (item.pinned) R.string.clip_unpin else R.string.clip_pin) to {
                        ClipHistory.togglePin(item.text)
                        showClipPanel()
                    },
                    getString(R.string.clip_delete) to {
                        ClipHistory.remove(item.text)
                        showClipPanel()
                    }
                )
            )
            true
        }
        return card
    }

    /**
     * 问一下 AI：弹窗提问，回答可直接插入输入框。
     * 面向「不想为了问一句话切到别的 App」的场景。
     */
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
        askAi(question, provider)
    }

    /** 流式回答面板里两个会持续变长的文本：思考过程（灰）+ 正文 */
    private var askThinkView: TextView? = null
    private var askBodyView: TextView? = null

    /** 思考区当前是否为展开状态（答完默认收起，避免几千字推理把正文挤到屏幕外） */
    private var askThinkExpanded = false

    /** 当前这次提问的协程；切换思考模式时要先取消旧的 */
    private var askJob: kotlinx.coroutines.Job? = null

    /** 底部 插入/关闭 那一行，重发前要清掉 */
    private var askActionRow: LinearLayout? = null

    /**
     * 问一下 AI：流式接收，边收边显示。
     *
     * 开思考时（[Prefs.askShowThinking]）先实时滚动模型的推理文字，再显示正文；
     * 关思考时直接逐字吐答案。两种都有「在动」的观感，不会像点了没反应。
     */
    private fun askAi(question: String, provider: com.aiime.keyboard.data.Provider) {
        val b = binding ?: return
        openPanel(b, getString(R.string.ask_ai_title))

        // 顶部开关：随时切换思考模式，切换后立刻用新设置重发一次
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        switchRow.addView(
            panelText(getString(R.string.ask_thinking_switch), pal.onSurface, 12.5f),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val thinkingSwitch = android.widget.Switch(this).apply {
            isChecked = Prefs.askShowThinking
            setOnCheckedChangeListener { _, checked ->
                Prefs.askShowThinking = checked
                // 设置变了就重新问一遍，不然用户会觉得开关没生效
                // resend=true：同一个问题的第二次发送，不要再往记忆里记一遍
                startAsk(question, provider, resend = true)
            }
        }
        switchRow.addView(thinkingSwitch)
        // 附图入口：宿主输入框里的文字 + 相册图片一起发；图片回来后自动重发
        askStreamImageButton = hwButton(getString(R.string.ask_ai_image) + " +") {
            startAskImagePick(false)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(dp(72), dp(32)).apply { marginStart = dp(6) }
        }
        switchRow.addView(askStreamImageButton)
        b.panelContent.addView(switchRow)

        // 有记忆时才出现：一键扔掉上文，避免旧话题污染新问题
        val clearRow = panelText(
            getString(R.string.ask_ai_ctx_reset),
            pal.accent, 11.5f
        ).apply {
            setPadding(0, 0, 0, dp(4))
            visibility = if (AiMemory.userTurns() > 0) View.VISIBLE else View.GONE
            setOnClickListener {
                AiMemory.clear()
                visibility = View.GONE
                toast(getString(R.string.ask_ai_ctx_cleared))
            }
        }
        b.panelContent.addView(clearRow)

        askThinkView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(ContextCompat.getColor(this@AiImeService, R.color.muted))
            setLineSpacing(dp(2).toFloat(), 1f)
            visibility = View.GONE
            setOnClickListener { toggleAskThink() }
        }
        askBodyView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(this@AiImeService, R.color.on_surface))
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        b.panelContent.addView(askThinkView)
        b.panelContent.addView(askBodyView)
        renderAskImage()

        startAsk(question, provider)
    }

    /** 发起（或按新设置重发）一次提问；旧请求先取消。
     *  @param resend true 表示同一个问题的重发（如切换思考开关），不重复记账 */
    private fun startAsk(
        question: String,
        provider: com.aiime.keyboard.data.Provider,
        resend: Boolean = false
    ) {
        askStreamQuestion = question
        askStreamProvider = provider
        askJob?.cancel()
        askActionRow?.let { (it.parent as? ViewGroup)?.removeView(it) }
        askActionRow = null

        val image = askAttachedImage
        val imageModel = if (image == null) "" else AiClient.visionModel(provider, Prefs.askVisionModel)
        val showThinking = Prefs.askShowThinking
        // 点下发送就先把思考区亮出来，否则推理模型前两秒静悄悄，用户以为没反应
        askThinkExpanded = true
        askThinkView?.tag = null
        askThinkView?.visibility = if (showThinking) View.VISIBLE else View.GONE
        askThinkView?.text = if (showThinking) getString(R.string.ask_ai_thinking) else ""
        // 思考区已经在提示了，正文区就空着，别两处一起闪「正在…」
        askBodyView?.text = if (showThinking) "" else getString(R.string.ask_ai_connecting)

        val ask = question.take(500)
        // 历史 + 本轮提问一起发：长按选词提问、切换思考开关重发都吃同一份记忆
        val turns = AiMemory.snapshot() + AiTurn(
            "user", ask, image?.let { listOf(it) } ?: emptyList()
        )
        askJob = scope.launch {
            var lastUiAt = 0L
            var lastThink = ""
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    AiClient.streamChat(
                        provider,
                        ASK_SYSTEM,
                        turns,
                        maxTokens = 500,
                        temperature = 0.6,
                        thinking = showThinking,
                        imageModel = imageModel
                    ) { think, content ->
                        // 思考全文每帧都留底，UI 才节流（150ms 一次，避免抖动）
                        lastThink = think
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - lastUiAt >= 150) {
                            lastUiAt = now
                            handler.post { renderAskStream(think, content) }
                        }
                    }
                }
            }
            val answer = result.getOrNull()
            if (answer.isNullOrBlank()) {
                // 失败原因直接摆出来，别都报一句「语音失败」让人无从下手
                val msg = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: getString(R.string.voice_failed)
                renderAskStreamFinal(lastThink, msg)
                addAskActionRow(question, null)
                return@launch
            }
            renderAskStreamFinal(lastThink, answer)
            addAskActionRow(question, answer)
            clearAskImage(silent = true)
            // 成功了才记账；失败重发不往历史里塞重复提问，开关重发同理
            if (!resend) {
                AiMemory.add("user", ask)
                AiMemory.add("assistant", answer)
            }
        }
    }

    /** 流式中间态：思考过程只留最后一段（推理动辄上千字），正文全量 */
    private fun renderAskStream(think: String, content: String) {
        if (think.isNotBlank()) {
            askThinkView?.visibility = View.VISIBLE
            val tail = if (think.length > 700) "…" + think.takeLast(700) else think
            askThinkView?.text = getString(R.string.ask_ai_thinking_label) + "\n" + tail
        }
        if (content.isNotBlank()) {
            askBodyView?.text = content
            followAskStream(true)
        } else if (think.isNotBlank()) {
            // 还在思考：贴住思考区尾部，让滚动的推理文字始终在视野里
            followAskStream(false)
        }
    }

    /** 收尾：正文定格；思考区折叠成一行，点击可展开全文 */
    private fun renderAskStreamFinal(think: String, answer: String) {
        askThinkExpanded = false
        if (think.isNotBlank()) {
            askThinkView?.apply {
                tag = think.trim()
                visibility = View.VISIBLE
                text = getString(R.string.ask_ai_thinking_done) + " · " + getString(R.string.ask_ai_thinking_expand)
            }
        } else {
            // 视觉模型（带图提问）往往不吐思考文本：发送时的「正在思考…」占位没人清，
            // 答完了还挂在屏幕上。没有思考内容就该把整块收掉。
            askThinkView?.apply {
                tag = null
                text = ""
                visibility = View.GONE
            }
        }
        askBodyView?.text = answer
        followAskStream(true)
    }

    /** 思考区的展开 / 收起 */
    private fun toggleAskThink() {
        val v = askThinkView ?: return
        val full = v.tag as? String
        if (full.isNullOrBlank()) return
        askThinkExpanded = !askThinkExpanded
        v.text = getString(R.string.ask_ai_thinking_done) +
            if (askThinkExpanded) {
                " · " + getString(R.string.ask_ai_thinking_collapse) + "\n" + full
            } else {
                " · " + getString(R.string.ask_ai_thinking_expand)
            }
        followAskStream(askThinkExpanded)
    }

    /**
     * 流式内容一直变长，不跟就会停在顶部看半截。
     * [stickToBottom] = true 贴整页底部（正文阶段），false 贴思考区尾部（思考阶段）。
     */
    private fun followAskStream(stickToBottom: Boolean) {
        val b = binding ?: return
        b.panelScroll.post {
            val target = if (stickToBottom) {
                b.panelContent.height
            } else {
                val think = askThinkView ?: return@post
                think.top + think.height - b.panelScroll.height + dp(56)
            }
            b.panelScroll.scrollTo(0, target.coerceAtLeast(0))
        }
    }

    private fun addAskActionRow(question: String, answer: String?) {
        val b = binding ?: return
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }
        if (answer != null) {
            row.addView(toolButton(getString(R.string.ask_ai_insert)) {
                closePanel()
                handler.postDelayed({
                    if (!replaceIfIntact(question, answer)) {
                        currentInputConnection?.commitText(answer, 1)
                    }
                }, 350)
            })
        }
        row.addView(toolButton(getString(R.string.dialog_close)) { closePanel() })
        b.panelContent.addView(row)
        askActionRow = row
    }

    /**
     * 若输入框末尾仍是 [original]，把它整段换成 [replacement]。
     * 用户已经动过那段文字就放弃，返回 false 交给调用方决定怎么处理。
     */
    private fun replaceIfIntact(original: String, replacement: String): Boolean {
        if (original.isEmpty()) return false
        val ic = currentInputConnection ?: return false
        val et = runCatching {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull() ?: return false
        val cursor = et.selectionEnd
        val full = et.text?.toString().orEmpty()
        if (cursor < original.length || full.length < cursor) return false
        if (full.substring(cursor - original.length, cursor) != original) return false
        return runCatching {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(original.length, 0)
            ic.commitText(replacement, 1)
            ic.endBatchEdit()
            true
        }.getOrDefault(false)
    }

    /**
     * 键盘内面板版的「对话框」：标题 + 说明文字 + 一行操作按钮。
     *
     * IME 里弹系统 Dialog 会连撞两堵墙——Material 的主题校验、对话框的 window token，
     * 见 [materialDialog] 的历史注释。用键盘自己的面板承载提示和操作最稳，
     * 视觉上也和键盘一致。
     */
    private fun showPanelDialog(
        title: String,
        message: String?,
        actions: List<Pair<String, () -> Unit>>
    ) {
        val b = binding ?: return
        openPanel(b, title)
        if (!message.isNullOrBlank()) {
            b.panelContent.addView(
                panelText(message, pal.onSurface, 12.5f)
                    .apply { setPadding(0, dp(6), 0, dp(10)) }
            )
        }
        if (actions.isEmpty()) return
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        actions.forEach { (label, action) ->
            row.addView(toolButton(label) { action() })
        }
        b.panelContent.addView(row)
    }

    /**
     * 输入法里所有交互都走 [showPanelDialog] 面板，不再弹系统 Dialog。
     *
     * 历史教训（两连崩）：
     * 1) MaterialAlertDialogBuilder(this) —— IME 不是 AppCompatActivity，主题不是
     *    AppCompat 后代，构造时直接 IllegalArgument 崩溃。
     * 2) MaterialAlertDialogBuilder(ContextThemeWrapper(this, 应用主题)) —— 主题过了，
     *    但包装后的 context 没有 window token，show() 时 BadTokenException 崩溃。
     *
     * 保留这个入口只给「确实需要系统级弹窗」的极少数场景；
     * 正常交互请用面板，视觉统一且不会踩 token 坑。
     */
    @Suppress("unused")
    private fun materialDialog(): android.app.AlertDialog.Builder =
        android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    /**
     * 候选网格：把整块键盘区域铺满候选，一屏看全这一页（最多 30 个）。
     * 顶行那一条横向滚动的空间太小，字多一点就得滑半天。
     */
    /** 候选网格入口（候选栏右侧的 ⌄） */
    private fun showCandidateGrid() = buildCandidateGrid()

    /**
     * 翻页并重建网格。
     *
     * 先把加载动画铺上、让这一帧渲染出去，再调 JNI 翻页：
     * 直接在点击回调里调 JNI 的话，词库大时会卡住当前帧，
     * 用户看到的是按钮按下去没反应。
     */
    private fun turnPage(prev: Boolean) {
        val b = binding ?: return
        b.panelContent.removeAllViews()
        b.panelContent.addView(loadingRow())
        handler.postDelayed({
            if (prev) RimeEngine.pagePrev() else RimeEngine.pageNext()
            buildCandidateGrid()
        }, 60)
    }

    /** 候选网格里的加载动画 */
    private fun loadingRow(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(28), 0, 0)
        }
        row.addView(android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleSmall).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this@AiImeService, R.color.accent)
            )
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
                .apply { marginEnd = dp(8) }
        })
        row.addView(panelText(getString(R.string.cand_loading), pal.muted, 12f))
        return row
    }

    private fun buildCandidateGrid() {
        val b = binding ?: return
        val comp = RimeEngine.composition() ?: return
        // 网格和顶行用同一套顺序，避免同一编码下两处第一不一样
        val pickCode = RimeEngine.rawInput()
        val list = orderCandidates(comp.candidates, pickCode)
        if (list.isEmpty()) return

        openPanel(b, "${comp.preedit} · 第 ${comp.pageNumber + 1} 页 · ${list.size} 个")
        val cols = 6
        list.chunked(cols).forEachIndexed { rowIdx, items ->
            val rowView = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            items.forEachIndexed { col, cand ->
                // cand.pageIndex 是页内原始下标，空槽已被过滤，网格自然左对齐
                rowView.addView(gridCell(cand.text, cand.pageIndex, pickCode))
            }
            // 末行补空位，保持每列等宽对齐
            while (rowView.childCount < cols) {
                rowView.addView(
                    android.widget.Space(this),
                    LinearLayout.LayoutParams(0, 1, 1f)
                )
            }
            b.panelContent.addView(rowView)
        }

        // 翻页：上一页 / 下一页都按实际页情况给，翻完重新铺一遍网格
        if (comp.pageNumber > 0 || !comp.isLastPage) {
            val nav = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, 0)
            }
            if (comp.pageNumber > 0) {
                nav.addView(toolButton(getString(R.string.cand_prev_page)) { turnPage(prev = true) })
            }
            if (!comp.isLastPage) {
                nav.addView(toolButton(getString(R.string.cand_next_page)) { turnPage(prev = false) })
            }
            b.panelContent.addView(nav)
        }
    }

    /** 网格里的一个候选格 */
    private fun gridCell(text: String, index: Int, code: String = ""): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        CjkFont.get(this@AiImeService)?.let { typeface = it }
        setTextColor(ContextCompat.getColor(this@AiImeService, R.color.on_surface))
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setBackgroundResource(R.drawable.bg_key)
        setPadding(dp(2), dp(9), dp(2), dp(9))
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            .apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
        setOnClickListener {
            tapFeedback(it)
            // 面板显示期间输入法失焦，先关再上屏
            closePanel()
            handler.postDelayed({
                rememberPick(code, text)
                RimeEngine.selectOnPage(index)
                RimeEngine.takeCommit()?.let { t -> commit(t) }
                refreshCandidates()
            }, 300)
        }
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

    private fun selectAllText() {
        val ic = currentInputConnection ?: return
        // 先试 App 自带的全选，不支持就自己设选区
        val handled = runCatching {
            ic.performContextMenuAction(android.R.id.selectAll)
        }.getOrDefault(false)
        if (handled) return
        runCatching {
            val et = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) ?: return
            val len = et.text?.length ?: 0
            if (len > 0) ic.setSelection(0, len)
        }.onFailure { Diag.e("selectAll failed", it) }
    }

    private fun copySelection() {
        val ic = currentInputConnection ?: return
        // 优先交给 App 自己复制：选区是 App 侧维护的，
        // 输入法 getSelectedText 在不少实现里拿不到（返回 null）
        val handled = runCatching {
            ic.performContextMenuAction(android.R.id.copy)
        }.getOrDefault(false)
        if (handled) {
            toast(getString(R.string.tools_copied))
            return
        }
        // 兜底：自己读选区写剪贴板
        val sel = runCatching { ic.getSelectedText(0)?.toString() }.getOrNull()
            ?: runCatching {
                val et = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
                    ?: return@runCatching null
                val st = et.selectionStart
                val en = et.selectionEnd
                val text = et.text?.toString()
                if (text != null && st in 0 until en && en <= text.length) {
                    text.substring(st, en)
                } else null
            }.getOrNull()
        if (sel.isNullOrEmpty()) {
            toast(getString(R.string.tools_no_selection))
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("aiime", sel))
        toast(getString(R.string.tools_copied))
    }

    private fun pasteFromClipboard() {
        val ic = currentInputConnection ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip
        val text = if (clip == null || clip.itemCount == 0) null else {
            clip.getItemAt(0).coerceToText(this)?.toString()
        }
        if (text.isNullOrEmpty()) {
            toast(getString(R.string.tools_empty_clip))
            return
        }
        ic.commitText(text, 1)
    }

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
        if (!isVisible || ctx == null || generating) return
        if (!Prefs.autoSuggest) return
        // 首次授权询问还开着：先让用户把话看完，别被自动生成抢了层
        if (accPromptPending) return
        if (ctx.signature == lastSuggestedSignature) return
        handler.postDelayed({
            val latest = ScreenContextStore.current
            if (latest != null && latest.signature == ctx.signature) generate(manual = false)
        }, 450)
    }

    private fun accessibilityOn(): Boolean = ScreenReaderService.isConnected()

    /** 状态栏一行短提示：读什么 + 读完做什么，读不到时直说缺无障碍 */
    private fun contextBarHint(): String = getString(
        if (accessibilityOn()) R.string.kb_need_context else R.string.kb_need_accessibility
    )

    /** 候选区占位：给完整解释 */
    private fun contextPlaceholderHint(): String {
        // 应用屏蔽了读屏（微信 8.0.52+）：占位也不能再写「切到聊天页即可生效」这种空话
        val blocked = ScreenContextStore.lastEmptyLabel
        if (blocked != null && accessibilityOn()) return getString(R.string.kb_context_blocked, blocked)
        return getString(
            if (accessibilityOn()) R.string.kb_need_context_body else R.string.kb_need_accessibility_body
        )
    }

    /**
     * 占位提示右侧要不要给「去开启」入口：
     * 只有无障碍没开时才给 —— 已经开了只是暂时没读到内容，点了也没地方可去。
     */
    private fun contextHintAction(): (() -> Unit)? =
        if (accessibilityOn()) null else ({ openAccessibilitySettings() })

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

    private fun updateContextBar() {
        val b = binding ?: return
        // 没开读屏权限时，顶行直接说明「点这里开启」，比干等上下文有用
        if (!ScreenReaderService.isEnabled(this)) {
            b.ctxText.text = getString(R.string.ctx_need_access)
            b.ctxDot.setBackgroundResource(R.drawable.bg_dot_off)
            return
        }
        // 用户自己关了「允许读取屏幕内容」：前台是什么都读不到，先说清是这个原因
        if (!Prefs.captureEnabled) {
            b.ctxText.text = getString(R.string.ctx_capture_off)
            b.ctxDot.setBackgroundResource(R.drawable.bg_dot_off)
            return
        }
        val ctx = ScreenContextStore.current
        if (ctx == null) {
            // 系统没给截图能力：更新后无障碍服务没重新绑定，得让用户关一次再开
            if (ScreenContextStore.screenshotBlocked) {
                b.ctxText.text = getString(R.string.ctx_recap)
                b.ctxDot.setBackgroundResource(R.drawable.bg_dot_off)
                return
            }
            // 扫过了但一个字都没拿到：目标应用把节点树藏了（微信 8.0.52 起）。
            // 这时还显示「读聊天内容后自动生成回复」就是假承诺，直说读不到。
            val blocked = ScreenContextStore.lastEmptyLabel
            b.ctxText.text =
                if (blocked != null) getString(R.string.ctx_blocked, blocked) else contextBarHint()
            b.ctxDot.setBackgroundResource(
                if (blocked != null) R.drawable.bg_dot_off else R.drawable.bg_dot
            )
            return
        }
        b.ctxDot.setBackgroundResource(R.drawable.bg_dot)
        // 整条交给 TextView：最多三行，放不下的由 ellipsize 显示省略号（不在这里硬截字）
        b.ctxText.text = if (ctx.lines.isEmpty()) ctx.appLabel else "${ctx.appLabel} · ${ctx.lastLine}"
    }

    /** 状态栏第二行的一帧：前缀（淡化） + 正文 + 是否已配置好 */
    private data class ModelFrame(val prefix: String, val body: String, val ready: Boolean)

    /**
     * 三个功能各跑各的模型，一行塞不下，所以轮播：
     * AI 用 [Provider.model]，语音转文字用 [Provider.asrModelName]，
     * 手写优先百度 OCR（配了 AK/SK 才算），否则复用智谱视觉模型。
     */
    private fun modelFrames(): List<ModelFrame> {
        val provider = Prefs.activeProvider()
        val usable = provider != null && provider.ready
        val unset = getString(R.string.kb_model_unset)
        // 账号名只是简称（「试用 AI」「智谱」），完整模型 ID 才是用户真正要看的：
        // 同一个服务商能配多个模型，光看简称分不出当前跑的是哪一档。
        val name = provider?.name.orEmpty()
        val balance = provider?.let { AccountCache.get(it.id)?.balanceText }
        val tail = if (!balance.isNullOrBlank()) " · $balance" else ""

        val ai = ModelFrame(
            getString(R.string.kb_model_prefix),
            if (usable) "$name · ${provider!!.model}$tail" else unset,
            usable
        )
        val asrReady = usable && provider!!.asrModelName.isNotBlank()
        val voice = ModelFrame(
            getString(R.string.kb_model_voice_prefix),
            if (asrReady) "$name · ${provider!!.asrModelName}$tail" else unset,
            asrReady
        )
        val baidu = Prefs.handwritingAk.isNotBlank() && Prefs.handwritingSk.isNotBlank()
        val hwProvider = handwritingProvider()
        val hw = ModelFrame(
            getString(R.string.kb_model_hw_prefix),
            when {
                baidu -> getString(R.string.kb_hw_model_baidu)
                hwProvider != null -> "$name · ${ZhipuVisionOcr.MODEL}$tail"
                else -> unset
            },
            baidu || hwProvider != null
        )
        return listOf(ai, voice, hw)
    }

    private fun updateAccountBar() {
        val b = binding ?: return
        val frames = modelFrames()
        val f = frames[modelFrame % frames.size]
        // 前缀只淡化颜色，字号与模型名一致
        b.accText.text = android.text.SpannableStringBuilder().apply {
            append(f.prefix)
            val end = length
            append(f.body)
            setSpan(
                android.text.style.ForegroundColorSpan(pal.muted), 0, end,
                android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        // 没配好的一帧加粗：轮播时一眼能分清「哪个功能还没通」
        b.accText.typeface = if (f.ready) {
            android.graphics.Typeface.DEFAULT
        } else {
            android.graphics.Typeface.DEFAULT_BOLD
        }
        // 提示可点：三帧轮播容易被当成静态文字，不点开就不知道这里能进账号面板
        b.accText.contentDescription = f.prefix + f.body
    }

    private fun refreshAccountQuietly() {
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) return
        if (AccountCache.get(provider.id) != null) {
            updateAccountBar()
            return
        }
        scope.launch {
            val info = withContext(Dispatchers.IO) {
                runCatching { AiClient.fetchAccount(provider) }.getOrNull()
            } ?: return@launch
            AccountCache.put(provider.id, info)
            updateAccountBar()
        }
    }

    /**
     * 引导用户开启「屏幕读取」无障碍权限。
     *
     * AI 建议要靠读屏拿聊天内容；没这个权限时模型只能看见输入框里那几个字，
     * 生成结果基本没用。所以用户主动点「重新生成」时必须有明确提示，
     * 而不是默默生成一个垃圾结果。
     *
     * @param onProceed 非空时额外给一个「仍然生成」选项（基于已有草稿硬生成）
     */
    private fun promptScreenAccess(onProceed: (() -> Unit)? = null) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += getString(R.string.acc_guide_go) to {
            closePanel()
            handler.postDelayed({ openAccessibilitySettings() }, 200)
        }
        if (onProceed != null) {
            actions += getString(R.string.acc_still_generate) to {
                closePanel()
                onProceed()
            }
        }
        actions += getString(R.string.dialog_cancel) to { closePanel() }
        showPanelDialog(
            getString(R.string.acc_guide_title),
            getString(R.string.acc_guide_body),
            actions
        )
    }

    /**
     * 首次弹键盘时主动问一次「允许轻语输入法获取无障碍权限？」。
     *
     * 系统不允许应用自己打开这个开关（WRITE_SECURE_SETTINGS 是系统签名权限），
     * 所以「同意」做成一步到位：直接跳到轻语这一条的详情页，用户打开开关、
     * 按返回就回到键盘 —— 不用自己在一层层设置里找。
     * 点了「暂不」同样记下，不再反复打扰；键盘里原有的
     * 「无障碍权限未获取，点此开启」提示保持不变。
     *
     * @return true 表示这次弹了询问面板，调用方应跳过自动生成
     */
    private fun maybePromptAccessFirstRun(): Boolean {
        if (Prefs.accPromptAnswered) return false
        if (ScreenReaderService.isEnabled(this)) {
            Prefs.accPromptAnswered = true
            return false
        }
        if (binding == null) return false
        accPromptPending = true
        handler.postDelayed({
            if (!isVisible || binding == null) {
                accPromptPending = false
                return@postDelayed
            }
            Prefs.accPromptAnswered = true
            Diag.d("acc prompt show")
            showPanelDialog(
                getString(R.string.acc_first_title),
                getString(R.string.acc_first_body),
                listOf(
                    // 与首页那个同文案的系统对话框保持同一顺序：左「暂不」右「允许」
                    getString(R.string.acc_first_later) to {
                        accPromptPending = false
                        closePanel()
                    },
                    getString(R.string.acc_first_allow) to {
                        accPromptPending = false
                        closePanel()
                        // 立刻跳，不要延迟：拉设置页会让键盘收起，
                        // onFinishInputView 里的 removeCallbacksAndMessages 会把延迟任务清掉
                        openAccessibilitySettings()
                    }
                )
            )
        }, 260)
        return true
    }

    /** 上一次看到的授权状态；null 表示还没观测过，避免首次弹键盘就误报「已开启」。 */
    private var lastAccEnabled: Boolean? = null

    /** 首次授权询问还挂在屏幕上：这段时间不自动生成，面板会被候选盖掉。 */
    private var accPromptPending = false

    /** 从设置页返回后发现权限已打开，给一句确认，省得用户怀疑有没有生效。 */
    private fun notifyAccessEnabled() {
        val now = ScreenReaderService.isEnabled(this)
        if (lastAccEnabled == false && now) toast(getString(R.string.acc_enabled_toast))
        lastAccEnabled = now
    }

    private fun openAccessibilitySettings() {
        if (!ScreenReaderService.openSettings(this)) toast(getString(R.string.acc_guide_title))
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
                    suggestions = emptyList()
                    lastSuggestedSignature = null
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
                            showPlaceholder(contextPlaceholderHint(), contextHintAction())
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
     * 打开内嵌面板。
     *
     * [fitContent] = true 时面板高度贴着内容收，同时把键盘区藏掉——
     * 输入法窗口高度本来就是由内容撑的，工具面板这种固定短内容如果不收，
     * 就会在竖屏长屏上留出一大片空白（机型越高空白越大，之前按 iQOO Z1 调过一版，
     * 换到 1440x3200 的机器又不对了）。让高度跟着内容走，任何机型都不会有空洞。
     */
    private fun openPanel(b: ViewKeyboardBinding, title: String, fitContent: Boolean = false) {
        // 从「问 AI 输入框」切到别的工具面板时，先把输入框收掉，别两层叠着
        if (askMode) closeAskPanel()
        b.panelTitle.text = title
        b.panelContent.removeAllViews()
        b.panelContent.minimumHeight = 0
        panelFitsContent = fitContent

        (b.panel.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.height = if (fitContent) ViewGroup.LayoutParams.WRAP_CONTENT
            else ViewGroup.LayoutParams.MATCH_PARENT
            b.panel.layoutParams = lp
        }
        b.kbColumn.visibility = if (fitContent) View.GONE else View.VISIBLE
        (b.panelScroll.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            if (fitContent) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.weight = 0f
            } else {
                lp.height = 0
                lp.weight = 1f
            }
            b.panelScroll.layoutParams = lp
        }
        b.panelScroll.isFillViewport = !fitContent
        b.panel.visibility = View.VISIBLE
        markOverlay(true)
    }

    private fun closePanel() {
        val b = binding ?: return
        b.panel.visibility = View.GONE
        // 还原成「吃满键盘区」的常态，否则再打开别的面板会继续贴着内容收
        b.kbColumn.visibility = View.VISIBLE
        panelFitsContent = false
        b.panelContent.minimumHeight = 0
        (b.panel.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            b.panel.layoutParams = lp
        }
        (b.panelScroll.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.height = 0
            lp.weight = 1f
            b.panelScroll.layoutParams = lp
        }
        b.panelScroll.isFillViewport = false
        markOverlay(false)
    }

    private fun panelText(text: String, color: Int, size: Float): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    // region 版本更新

    /**
     * 键盘里实时检查更新：有新版就在顶部出一行「有新版本 vX 可用 · 去更新」。
     * 不做时间节流，每次弹键盘都查；只防并发重复请求。
     */
    private fun maybeCheckUpdate(b: ViewKeyboardBinding) {
        Updater.cachedLatest?.let {
            renderUpdateBar(b, it)
            return
        }
        if (updateChecking) return
        if (Updater.manifestUrl().isEmpty()) return
        Prefs.updateLastCheck = System.currentTimeMillis()
        updateChecking = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { Updater.checkForUpdate() }
                    .onFailure { Diag.d("update(svc) failed: ${it.message}") }
            }
            updateChecking = false
            val info = result.getOrNull() ?: return@launch
            Updater.cachedLatest = info
            binding?.let { renderUpdateBar(it, info) }
        }
    }

    private fun renderUpdateBar(b: ViewKeyboardBinding, info: Updater.Info) {
        // 点过「暂不更新」的版本不在键盘里反复提
        if (info.displayName == Prefs.updateSkippedVersion) {
            if (b.updateBar.visibility != View.GONE) b.updateBar.visibility = View.GONE
            return
        }
        b.updateText.text = getString(R.string.kb_update_text, info.displayName)
        b.updateText.setTextColor(pal.accent)
        b.btnUpdateGo.setTextColor(pal.accent)
        if (b.updateBar.visibility != View.VISIBLE) b.updateBar.visibility = View.VISIBLE
    }

    /** 输入法服务弹不了系统安装器，跳主界面走「弹窗 → 下载 → 安装」整条流程。 */
    private fun openUpdatePage() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_OPEN_UPDATE, true)
        runCatching { startActivity(intent) }
        requestHideSelf(0)
    }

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
