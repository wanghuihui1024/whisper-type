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
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.aiime.keyboard.R
import com.aiime.keyboard.Diag
import com.aiime.keyboard.SettingsActivity
import com.aiime.keyboard.ai.AccountCache
import com.aiime.keyboard.ai.AiClient
import com.aiime.keyboard.ai.AiException
import com.aiime.keyboard.ai.PredictEngine
import com.aiime.keyboard.ai.AsrClient
import com.aiime.keyboard.ai.BaiduOcr
import com.aiime.keyboard.ai.ReplyEngine
import com.aiime.keyboard.ai.VoiceRecorder
import com.aiime.keyboard.context.ScreenContext
import com.aiime.keyboard.context.ScreenContextStore
import com.aiime.keyboard.context.ScreenReaderService
import com.aiime.keyboard.data.PredictMemory
import com.aiime.keyboard.data.ClipHistory
import com.aiime.keyboard.data.Phrase
import com.aiime.keyboard.data.PhraseStore
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.databinding.ViewKeyboardBinding
import com.aiime.keyboard.ui.HandwritingView
import com.aiime.keyboard.theme.SkinDrawables
import com.aiime.keyboard.theme.SkinManager
import com.aiime.keyboard.rime.PinyinGuess
import com.aiime.keyboard.rime.RimeEngine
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

class AiImeService : InputMethodService() {

    companion object {
        @Volatile
        var instance: AiImeService? = null

        @Volatile
        var isVisible: Boolean = false
            private set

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
    }

    private var binding: ViewKeyboardBinding? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())

    private var page: Page = Page.LETTERS
    private var layout: String = Prefs.LAYOUT_QWERTY
    private var shift = false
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

    /** 左下角是否正显示分号（组合态）；用于避免每次都重建键盘 */
    private var semiSlotActive = false

    private var hwPane: android.widget.FrameLayout? = null
    private var hwView: HandwritingView? = null
    private var hwRecognizing = false
    private var hwButton: TextView? = null
    private var askPane: android.widget.FrameLayout? = null
    private var askInput: android.widget.EditText? = null
    private var askAnswerView: TextView? = null
    private var askInsertRow: LinearLayout? = null
    private val askBuffer = StringBuilder()
    private var askAnswerText: String = ""
    private var askBusy = false
    private var askMode = false
    private var candidateBar: LinearLayout? = null
    private var preeditView: TextView? = null
    private var candidateRow: LinearLayout? = null
    private var pageRow: LinearLayout? = null
    private var prevPageBtn: TextView? = null
    private var nextPageBtn: TextView? = null
    private var candidateScroll: android.widget.HorizontalScrollView? = null
    private var cursorLeftBtn: TextView? = null
    private var cursorRightBtn: TextView? = null
    private var cursorRepeat: Runnable? = null
    private var expandBtn: TextView? = null
    private var expandPanel: android.widget.ScrollView? = null
    private var expandRows: LinearLayout? = null

    /** 候选栏展开成多行：一屏看十几个候选，省掉左右翻页 */
    private var candidatesExpanded = false

    /** 展开时最多铺几行候选 */
    private val expandRowsMax = 3

    /** 最近一次上屏内容与时间，用于撤销 */
    private var undoText: String? = null
    private var undoAt = 0L

    /** 引导气泡等布局宽度的重试次数，见 showToolsHintOnce */
    private var toolsHintTries = 0

    private enum class Page { LETTERS, SYMBOLS, SYMBOLS2, SYMBOLS3, SYMBOLS4, EMOJI }

    private sealed interface KeyAction {
        data class Text(val value: String) : KeyAction
        data object Shift : KeyAction
        data object Delete : KeyAction
        data object Enter : KeyAction
        data object Space : KeyAction
        data object ToSymbols : KeyAction
        data object ToLetters : KeyAction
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
    private val candidateRowHeightDp = 34

    /** 当前皮肤取色表：每次都按「皮肤 + 明暗模式」实时解析，换肤后立即生效。 */
    private val pal get() = SkinManager.palette()

    /** 设置页里改完皮肤或明暗模式后，键盘当场重绘；没显示时不折腾。 */
    private val skinListener: () -> Unit = {
        if (isVisible) handler.post { runCatching { setInputView(onCreateInputView()) } }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Diag.d("svc onCreate")
        runCatching { window?.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT)) }
        SkinManager.addListener(skinListener)
        // 联想索引 2MB，读 assets 放到后台，避免阻塞输入法服务启动
        scope.launch(Dispatchers.IO) { PredictEngine.load(this@AiImeService) }
    }

    override fun onCreateInputView(): View {
        Diag.d("onCreateInputView enter")
        val b = runCatching { ViewKeyboardBinding.inflate(layoutInflater) }
            .onFailure { Diag.e("inflate keyboard failed", it) }
            .getOrElse { return fallbackInputView() }
        binding = b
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
        b.btnKeyboard.setOnClickListener { toggleKeyboard() }
        b.btnHide.setOnClickListener { requestHideSelf(0) }
        b.btnVoice.setOnClickListener { toggleVoiceInput() }
        hwButton = b.btnHandwriting
        b.btnHandwriting.setOnClickListener { toggleHandwriting() }
        updateHandwritingButton(false)
        b.root.post { updateContextBar(); updateAccountBar() }
        b.toolsHint.setOnClickListener { hideToolsHint(b) }
        // 气泡要等 btnTools 量完宽高才摆得准，所以放到下一帧
        b.root.post { showToolsHintOnce(b) }
        setupCandidateBar(b)
        setupHandwritingPanel(b)
        setupAskPanel(b)
        renderKeyboard()
        updateMode()
        showPlaceholder(contextPlaceholderHint())
        RimeEngine.prepareAsync(this) { ok ->
            Diag.d("rime prepare done ok=$ok")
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
        b.root.background = SkinDrawables.keyboardBg(pal)
        b.panel.setBackgroundColor(pal.surface)

        b.ctxDot.background = SkinDrawables.dot(pal)
        b.ctxText.setTextColor(pal.muted)
        b.accText.setTextColor(pal.accent)
        b.btnHandwriting.setTextColor(pal.muted)
        b.btnTools.setTextColor(pal.muted)
        // 铅笔图标跟着皮肤走，TextColor 管不到 compound drawable
        b.btnTools.setCompoundDrawableTintList(ColorStateList.valueOf(pal.muted))
        b.toolsHintText.setTextColor(pal.accent)
        b.toolsHintText.background = SkinDrawables.hintBubble(pal)
        b.toolsHintCaret.setColorFilter(pal.accentSoft)
        b.btnKeyboard.setTextColor(pal.accent)
        b.btnKeyboard.background = null
        b.btnVoice.setColorFilter(pal.muted)
        b.btnSettings.setColorFilter(pal.muted)
        b.btnHide.setColorFilter(pal.muted)

        b.panelTitle.setTextColor(pal.accent)
        b.panelClose.setTextColor(pal.muted)

        // 顶部的 1dp 分隔线（布局里 kbColumn 的第一个子 View）
        b.kbColumn.getChildAt(0)?.setBackgroundColor(pal.stroke)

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
        Diag.d("onStartInputView viewShown=${isInputViewShown}")
        // 皮肤或明暗模式在上次弹出之后变过：整块重建，别让旧配色残留
        if (binding != null && builtSkin != skinSignature()) {
            runCatching { setInputView(onCreateInputView()) }
        }
        // 默认进字母键盘：打开输入框第一诉求是打字，AI 建议按需切换
        keyboardVisible = true
        chinese = Prefs.chineseMode
        // 新的输入会话不继承上次的联想
        predictList = emptyList()
        layout = Prefs.keyboardLayout
        applyLayoutSchema()
        RimeEngine.prepareAsync(this) { refreshCandidates() }
        ScreenContextStore.listener = { ctx -> onContextChanged(ctx) }
        renderKeyboard()
        updateMode()
        updateContextBar()
        updateAccountBar()
        refreshAccountQuietly()
        if (Prefs.autoSuggest) {
            handler.postDelayed({ generate(manual = false) }, 700)
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        isVisible = false
        // 离开输入框（例如退出聊天页）后联想必须失效，
        // 否则下次进来会看到上一条消息末尾词的下文联想
        predictList = emptyList()
        ScreenContextStore.listener = null
        handler.removeCallbacksAndMessages(null)
        RimeEngine.clearComposition()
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

    private val voiceTick = object : Runnable {
        override fun run() {
            if (recorder.isRecording) {
                val sec = (recorder.elapsedMs / 1000).toInt()
                voiceStatus = if (voiceChars > 0) {
                    "● 录音中 %d:%02d · 已上屏 %d 字".format(sec / 60, sec % 60, voiceChars)
                } else {
                    "● 录音中 %d:%02d   说完停顿即可出字".format(sec / 60, sec % 60)
                }
                applyVoiceStatus()
                handler.postDelayed(this, 250)
            } else if (recognizing) {
                voiceDots = (voiceDots + 1) % 4
                voiceStatus = "正在识别" + ".".repeat(voiceDots)
                applyVoiceStatus()
                handler.postDelayed(this, 400)
            }
        }
    }

    /** 只刷新编码行，不重建候选，避免每 250ms 抖动 */
    private fun applyVoiceStatus() {
        val text = voiceStatus ?: return
        val bar = candidateBar ?: return
        val preedit = preeditView ?: return
        if (!keyboardVisible) return
        bar.visibility = View.VISIBLE
        preedit.visibility = View.VISIBLE
        preedit.text = text
    }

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
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            toast(getString(R.string.voice_need_permission))
            openAppSettings()
            return
        }
        if (Prefs.activeProvider()?.ready != true) {
            toast(getString(R.string.voice_need_provider))
            // 直接送到设置页，省得用户自己找入口
            runCatching { openSettings() }
            return
        }
        if (!recorder.start()) {
            toast(getString(R.string.voice_record_failed))
            return
        }
        updateVoiceIcon()
        voiceChars = 0
        voiceCommitted.setLength(0)
        voiceDots = 0
        handler.removeCallbacks(voiceTick)
        handler.post(voiceTick)
        handler.removeCallbacks(autoStopVoice)
        handler.postDelayed(autoStopVoice, 30_000)
        startChunkLoop()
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
                val quiet = recorder.level < 0.02f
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
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) return
        asrMutex.withLock {
            val text = runCatching {
                AsrClient.transcribe(provider, VoiceRecorder.toWav(pcm), PredictMemory.hotWords(30))
            }.getOrNull()
            if (!text.isNullOrBlank() && isMeaningful(text)) {
                withContext(Dispatchers.Main) {
                    if (!tryVoiceCommand(text)) appendVoiceText(text)
                }
            }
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

    /** 语音结果直接插入，不触发联想，避免打断正在进行的下一段识别 */
    private fun appendVoiceText(text: String) {
        Diag.d("voice chunk=\"${text}\", len=${text.length}")
        currentInputConnection?.commitText(text, 1)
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
            // 等分段循环把在途请求收完，再补最后一段，保证顺序
            runCatching { voiceJob?.join() }
            if (tail != null) transcribeChunk(tail)
            // 全部段落上屏后收尾：开了翻译就译，否则只整理标点
            if (Prefs.voiceTranslateEnabled) translateVoicePass() else applyPunctuationPass()
            recognizing = false
            updateVoiceIcon()
            val produced = voiceChars
            clearVoiceStatus()
            refreshCandidates()
            if (produced == 0) toast(getString(R.string.voice_no_result))
        }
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

        val ic = currentInputConnection ?: return
        val et = runCatching {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull() ?: return
        val full = et.text?.toString().orEmpty()
        val cursor = when {
            et.selectionEnd in 1..full.length -> et.selectionEnd
            else -> full.length
        }
        if (cursor < raw.length || full.length < cursor) return
        if (full.substring(cursor - raw.length, cursor) != raw) return

        runCatching {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(raw.length, 0)
            ic.commitText(translated, 1)
            ic.endBatchEdit()
        }.onSuccess {
            Diag.d("voice translated: ${raw.length} -> ${translated.length}")
            voiceChars = translated.length
            voiceCommitted.setLength(0)
            voiceCommitted.append(translated)
        }.onFailure { Diag.e("translate apply failed", it) }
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

        val ic = currentInputConnection ?: return

        // 替换前先确认「语音文本还在原处、没被用户改过」，
        // 否则按长度删除会误删用户手动输入的内容
        val et = runCatching {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull() ?: return
        val cursor = et.selectionEnd
        val full = et.text?.toString().orEmpty()
        if (cursor < raw.length || full.length < cursor) return
        if (full.substring(cursor - raw.length, cursor) != raw) {
            Diag.d("punct skipped: 文本已被用户改动")
            return
        }

        runCatching {
            ic.beginBatchEdit()
            // 光标此刻停在语音文本末尾，往前删掉原文再写入整理版
            ic.deleteSurroundingText(raw.length, 0)
            ic.commitText(fixed, 1)
            ic.endBatchEdit()
        }.onFailure { Diag.e("punct apply failed", it) }
            .onSuccess {
                Diag.d("punct applied: ${raw.length} -> ${fixed.length}")
                voiceChars = fixed.length
                voiceCommitted.setLength(0)
                voiceCommitted.append(fixed)
            }
    }

    private val autoStopVoice = Runnable {
        if (recorder.isRecording) finishVoiceInput()
    }

    private fun updateVoiceIcon() {
        val icon = binding?.btnVoice ?: return
        val active = recorder.isRecording || recognizing
        icon.setColorFilter(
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
        val rows = when (page) {
            Page.LETTERS -> if (layout == Prefs.LAYOUT_QWERTY) letterRows() else t9Rows()
            Page.SYMBOLS -> symbolRows()
            Page.SYMBOLS2 -> symbolRows2()
            Page.SYMBOLS3 -> symbolRows3()
            Page.SYMBOLS4 -> symbolRows4()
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
    }

    private fun buildKey(spec: KeySpec): TextView {
        val key = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, spec.weight)
                .apply {
                    marginStart = dp(2)
                    marginEnd = dp(2)
                    topMargin = dp(3)
                    bottomMargin = dp(3)
                }
            gravity = Gravity.CENTER
            text = spec.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, spec.textSize)
            includeFontPadding = false
            isClickable = true
            isFocusable = false
            background = when {
                spec.accent -> SkinDrawables.keyAccent(pal)
                spec.highlight -> SkinDrawables.pillAccent(pal)
                else -> SkinDrawables.key(pal)
            }
            setTextColor(
                when {
                        spec.accent -> pal.onAccent
                        spec.highlight -> pal.accent
                        else -> pal.onSurface
                    }
            )
        }
        key.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            onKey(spec.action)
        }
        if (spec.action is KeyAction.Delete) {
            deleteKeyView = key
            // 长按删除键直接清空整个输入框，比一个个删快得多
            key.setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                clearAllText()
                true
            }
        }
        if (spec.action is KeyAction.Space) {
            setupSpaceCursorDrag(key)
        }
        if (spec.action is KeyAction.ToggleChinese) {
            key.setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                showSchemaPanel()
                true
            }
        }
        return key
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
     */
    private fun shiftSlotKey(): KeySpec =
        if (chinese && RimeEngine.isComposing() && !shift) {
            KeySpec(";", 1.3f, KeyAction.Text(";"), textSize = 21f)
        } else {
            KeySpec("⇧", 1.3f, KeyAction.Shift, highlight = shift, textSize = 17f)
        }

    private fun charKey(c: Char): KeySpec {
        val label = if (shift) c.uppercaseChar().toString() else c.toString()
        return KeySpec(label, 1f, KeyAction.Text(label))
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
                KeySpec(
                    if (chinese) getString(R.string.key_chinese) else getString(R.string.key_english),
                    1f, KeyAction.ToggleChinese, highlight = chinese, textSize = 13f
                ),
                KeySpec("空格", 1f, KeyAction.Space, textSize = 13f),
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

    private fun letterRows(): List<RowSpec> = listOf(
        RowSpec("qwertyuiop".map { charKey(it) }),
        // 分号在输入过程中会顶替左下角的 ⇧（见 shiftSlotKey），这里只留单引号并占满剩余宽度
        RowSpec(
            listOf(KeySpec("", 0.5f, KeyAction.Spacer)) +
                "asdfghjkl".map { charKey(it) } +
                listOf(KeySpec("'", 1.0f, KeyAction.Text("'"), textSize = 18f))
        ),
        RowSpec(
            listOf(shiftSlotKey()) + "zxcvbnm".map { charKey(it) } + listOf(
                KeySpec("⌫", 1.3f, KeyAction.Delete, textSize = 19f)
            )
        ),
        RowSpec(
            listOf(
                KeySpec(
                    if (chinese) getString(R.string.key_chinese) else getString(R.string.key_english),
                    1.15f,
                    KeyAction.ToggleChinese,
                    highlight = chinese,
                    textSize = 15f
                ),
                KeySpec("123", 1.1f, KeyAction.ToSymbols, textSize = 16f),
                KeySpec(",", 0.8f, KeyAction.Text(",")),
                KeySpec(";", 0.8f, KeyAction.Text(";")),
                KeySpec("空格", 3.0f, KeyAction.Space, textSize = 15f),
                KeySpec(".", 0.8f, KeyAction.Text(".")),
                KeySpec(enterLabel(), 1.4f, KeyAction.Enter, accent = true, textSize = 15f)
            )
        )
    )

    /** 表情页：常用 emoji，点一下直接上屏 */
    private fun emojiRows(): List<RowSpec> {
        val faces = listOf("😀", "😂", "🤣", "😊", "😍", "😘", "😎", "🤔", "😅", "😭")
        val hands = listOf("👍", "👎", "👏", "🙏", "💪", "🤝", "✌️", "👌", "🫶", "🤞")
        val misc = listOf("❤️", "💔", "🔥", "⭐", "🎉", "🎁", "☕", "🌙", "☀️", "🍀")
        return listOf(
            RowSpec(faces.map { KeySpec(it, 1f, KeyAction.Text(it), textSize = 20f) }),
            RowSpec(hands.map { KeySpec(it, 1f, KeyAction.Text(it), textSize = 20f) }),
            RowSpec(misc.map { KeySpec(it, 1f, KeyAction.Text(it), textSize = 20f) }),
            symbolBottomRow()
        )
    }

    /** 符号页统一底部行：ABC / 空格 / 回车 +「»」切到下一个符号页 */
    private fun symbolBottomRow(): RowSpec = RowSpec(
        listOf(
            KeySpec("ABC", 1.15f, KeyAction.ToLetters, textSize = 15f),
            KeySpec(",", 0.8f, KeyAction.Text(",")),
            KeySpec("空格", 2.5f, KeyAction.Space, textSize = 15f),
            KeySpec(".", 0.8f, KeyAction.Text(".")),
            KeySpec("»", 0.8f, KeyAction.NextSymbol, textSize = 17f),
            KeySpec(enterLabel(), 1.35f, KeyAction.Enter, accent = true, textSize = 15f)
        )
    )

    /** 符号页 1：数字 + 常用西文符号 + 基本括号 */
    private fun symbolRows(): List<RowSpec> = listOf(
        RowSpec("1234567890".map { KeySpec(it.toString(), 1f, KeyAction.Text(it.toString()), textSize = 20f) }),
        RowSpec(listOf("@", "#", "$", "%", "&", "*", "-", "+", "=", "/").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = 20f)
        }),
        RowSpec(
            listOf("(", ")", "[", "]", "{", "}", "<", ">").map {
                KeySpec(it, 1f, KeyAction.Text(it), textSize = 20f)
            } + listOf(KeySpec("⌫", 1.2f, KeyAction.Delete, textSize = 19f))
        ),
        symbolBottomRow()
    )

    /** 符号页 2：中文标点与各类括号书名号 */
    private fun symbolRows2(): List<RowSpec> = listOf(
        RowSpec(listOf("《", "》", "〈", "〉", "【", "】", "「", "」", "\u301D", "\u301E").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = 19f)
        }),
        RowSpec(
            listOf("『", "』", "〔", "〕", "〖", "〗", "\u201C", "\u201D").map {
                KeySpec(it, 1f, KeyAction.Text(it), textSize = 19f)
            } + listOf(KeySpec("⌫", 1.2f, KeyAction.Delete, textSize = 19f))
        ),
        RowSpec(listOf("、", "。", "，", "；", "：", "？", "！", "…", "—").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = 19f)
        }),
        symbolBottomRow()
    )

    /** 符号页 3：罗马数字 + 圈号 + 全角数字 */
    private fun symbolRows3(): List<RowSpec> = listOf(
        RowSpec(listOf("Ⅰ", "Ⅱ", "Ⅲ", "Ⅳ", "Ⅴ", "Ⅵ", "Ⅶ", "Ⅷ", "Ⅸ", "Ⅹ").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = 20f)
        }),
        RowSpec(listOf("ⅰ", "ⅱ", "ⅲ", "ⅳ", "ⅴ", "ⅵ", "ⅶ", "ⅷ", "ⅸ", "ⅹ").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = 20f)
        }),
        RowSpec(listOf("①", "②", "③", "④", "⑤", "⑥", "⑦", "⑧", "⑨", "⑩").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = 20f)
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


    /** 符号页 4：数学运算 / 箭头 / 货币 / 单位 */
    private fun symbolRows4(): List<RowSpec> = listOf(
        RowSpec(listOf("±", "×", "÷", "≠", "≤", "≥", "≈", "∞", "√", "∑", "∫").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = 19f)
        }),
        RowSpec(
            listOf("→", "←", "↑", "↓", "⇒", "⇐", "⇑", "⇓", "↔", "↕").map {
                KeySpec(it, 1f, KeyAction.Text(it), textSize = 19f)
            } + listOf(KeySpec("⌫", 1.2f, KeyAction.Delete, textSize = 19f))
        ),
        RowSpec(listOf("￥", "€", "£", "¢", "₩", "₽", "₹", "°", "℃", "℉").map {
            KeySpec(it, 1f, KeyAction.Text(it), textSize = 19f)
        }),
        symbolBottomRow()
    )


    private fun onKey(action: KeyAction) {
        // 一开始打字就把引导气泡收走：它压在键位上，别挡着敲字
        binding?.let { hideToolsHint(it) }
        when (action) {
            is KeyAction.Text -> onText(action.value)
            KeyAction.Space -> onSpace()
            KeyAction.Shift -> {
                shift = !shift
                renderKeyboard()
            }
            KeyAction.Delete -> deleteBackward()
            KeyAction.Enter -> {
                if (askMode) {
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
            KeyAction.NextSymbol -> {
                page = when (page) {
                    Page.SYMBOLS -> Page.SYMBOLS2
                    Page.SYMBOLS2 -> Page.SYMBOLS3
                    Page.SYMBOLS3 -> Page.SYMBOLS4
                    Page.SYMBOLS4 -> Page.EMOJI
                    else -> Page.SYMBOLS
                }
                renderKeyboard()
            }
            KeyAction.ToggleChinese -> {
                chinese = !chinese
                Prefs.chineseMode = chinese
                RimeEngine.setAscii(!chinese)
                if (!chinese) {
                    RimeEngine.clearComposition()
                }
                renderKeyboard()
                refreshCandidates()
            }
            KeyAction.Spacer -> Unit
        }
    }

    /** 字母/标点：中文模式先喂给 Rime，未被吞掉才原样上屏。 */
    private fun onText(text: String) {
        binding?.let { hideToolsHint(it) }
        if (!chinese || !RimeEngine.isReady || shift) {
            commit(text)
            return
        }
        var handled = false
        text.forEach { ch ->
            if (RimeEngine.input(RimeEngine.keyCodeOf(ch))) handled = true
        }
        val committed = RimeEngine.takeCommit()
        when {
            committed != null -> commit(committed)
            !handled -> commit(text)
        }
        Diag.d(
            "onText '$text' ready=${RimeEngine.isReady} chinese=$chinese handled=$handled " +
                "preedit='${RimeEngine.preedit()}' cands=${RimeEngine.composition()?.candidates?.size ?: -1}"
        )
        refreshCandidates()
    }

    private fun onSpace() {
        if (chinese && RimeEngine.isReady && RimeEngine.isComposing()) {
            RimeEngine.input(RimeEngine.KEY_SPACE)
            RimeEngine.takeCommit()?.let { commit(it) }
            refreshCandidates()
        } else {
            commit(" ")
        }
    }

    private fun commit(text: String) {
        if (askMode) {
            insertIntoAskInput(text)
            return
        }
        currentInputConnection?.commitText(text, 1)
        // 记录可撤销内容：太短的不值得记，长按删除也能删
        if (text.isNotEmpty() && !text.all { it.isWhitespace() }) {
            undoText = text
            undoAt = System.currentTimeMillis()
            Diag.d("undo armed: \"$text\"")
            // 3 秒后自动收起撤销键，避免长期占位
            handler.postDelayed({ if (!canUndoNow()) refreshCandidates() }, 3100)
        } else {
            undoText = null
        }
        // 上屏后触发下文联想（开关控制）
        if (chinese && Prefs.predictEnabled && text.isNotBlank() && !text.all { it.isWhitespace() }) {
            predictList = PredictEngine.suggest(text, Prefs.predictCount)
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
        val bar = candidateBar ?: return
        val preedit = preeditView ?: return
        if (!keyboardVisible) return
        bar.visibility = View.VISIBLE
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
        key.background = SkinDrawables.keyAccent(pal)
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
                key.background = SkinDrawables.key(pal)
                key.setTextColor(pal.onSurface)
            }
        })
        deletePulse = null
        runCatching { set.start() }
    }

    private fun deleteBackward() {
        countDeleteForHint()
        if (askMode && !RimeEngine.isComposing()) {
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
            ic.deleteSurroundingText(1, 0)
        }
        refreshCandidates()
    }

    private fun sendEnter() {
        if (!sendDefaultEditorAction(true)) {
            commit("\n")
        }
    }

    // endregion

    // region 建议

    private fun generate(manual: Boolean) {
        val b = binding ?: return
        if (generating) return
        val provider = Prefs.activeProvider()
        if (provider == null || !provider.ready) {
            showSetupPrompt()
            if (manual) toast(getString(R.string.toast_need_key))
            return
        }
        val ctx = ScreenContextStore.current
        if (ctx == null && !manual) {
            showPlaceholder(contextPlaceholderHint())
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

    /**
     * 短语候选：点击时先清掉拼音组合，再把短语整段上屏。
     * 用主题色描边区分，避免和 Rime 候选混淆。
     */
    private fun phraseChip(phrase: Phrase): TextView = TextView(this).apply {
        text = phrase.text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(pal.accent)
        background = SkinDrawables.pillSoft(pal)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(6), dp(12), dp(6))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = dp(6) }
        isClickable = true
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            RimeEngine.clearComposition()
            commit(phrase.text)
            predictList = emptyList()
            refreshCandidates()
        }
    }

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
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            commit(this.text.toString())
        }
        setOnLongClickListener {
            showReplyActions(this)
            true
        }
    }

    /** 回复候选的长按菜单：复制，或按不同方向重写这一条 */
    private fun showReplyActions(view: TextView) {
        val items = arrayOf(
            getString(R.string.reply_copy),
            getString(R.string.reply_rephrase),
            getString(R.string.reply_shorter),
            getString(R.string.reply_formal)
        )
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("reply", view.text))
                        toast(getString(R.string.toast_copied))
                    }
                    1 -> rewriteChip(view, getString(R.string.reply_ask_rephrase))
                    2 -> rewriteChip(view, getString(R.string.reply_ask_shorter))
                    3 -> rewriteChip(view, getString(R.string.reply_ask_formal))
                }
            }
            .show()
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

    private fun showPlaceholder(text: String) {
        val b = binding ?: return
        b.suggestList.removeAllViews()
        b.progress.visibility = if (generating) View.VISIBLE else View.GONE
        b.suggestList.addView(TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(pal.muted)
            setPadding(dp(4), dp(8), dp(8), dp(8))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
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

    /** 仅调试用：直接开/关手写面板。 */
    fun debugToggleHandwriting() {
        toggleHandwriting()
    }

    /** 仅调试用：打开编辑工具面板（含「问一下 AI」）。 */
    fun debugOpenTools() {
        showEditTools()
    }

    /** 仅调试用：直接打开问 AI 面板。 */
    fun debugOpenAsk() {
        openAskPanel()
    }

    /** 仅调试用：切换多行候选展开。 */
    fun debugToggleExpand() {
        toggleExpand()
    }

    /** 仅调试用：绕开触摸注入限制，直接喂按键（等同依次点按字母键）。 */
    fun debugType(text: String) {
        text.forEach { onText(it.toString()) }
    }

    /** 仅调试用：选中当前页第 index 个候选上屏，等同点候选。 */
    fun debugPick(index: Int) {
        if (!RimeEngine.isComposing()) {
            Diag.d("debugPick skipped: not composing")
            return
        }
        RimeEngine.selectOnPage(index)
        RimeEngine.takeCommit()?.let { commit(it) }
        refreshCandidates()
        Diag.d(
            "debugPick $index committed='$undoText' predict=${predictList.size} " +
                "composing=${RimeEngine.isComposing()}"
        )
    }

    /** 仅调试用：把候选栏的显隐与各行高度打到 logcat，免截图判断有没有残留空行。 */
    fun debugDumpBar() {
        val bar = candidateBar ?: return
        val kids = (0 until bar.childCount).joinToString(" | ") { i ->
            val c = bar.getChildAt(i)
            "#$i ${c.javaClass.simpleName} vis=${c.visibility} h=${c.height}"
        }
        Diag.d(
            "BAR vis=${bar.visibility} h=${bar.height} [$kids] " +
                "rowKids=${candidateRow?.childCount} pageRowVis=${pageRow?.visibility} " +
                "preeditVis=${preeditView?.visibility} preedit='${preeditView?.text}' " +
                "scrollVis=${candidateScroll?.visibility}"
        )
        // 顶部两行状态栏：确认提示行拿到的宽度够、没被省略号吃掉
        val sb = binding
        if (sb != null) {
            val ctx = sb.ctxText
            val cut = ctx.layout?.let { if (it.lineCount > 0) it.getEllipsisCount(0) else 0 } ?: -1
            Diag.d(
                "STATUS h=${sb.statusBar.height} hintH=${sb.hintRow.height} " +
                    "actionH=${sb.actionRow.height} ctxW=${ctx.width} " +
                    "ctxLen=${ctx.text.length} ellipsis=$cut accW=${sb.accText.width}"
            )
        }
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
        }
        column.addView(question)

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
        // 三个按钮同权重：都是同级操作，主次靠颜色区分（发送用强调色），不靠宽度
        buttons.addView(hwButton(getString(R.string.ask_ai_send), accent = true) {
            sendAskQuestion()
        }, btnParams(1f))
        column.addView(buttons)

        val answer = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(pal.onSurface)
            setPadding(dp(2), dp(8), dp(2), dp(2))
            visibility = View.GONE
        }
        column.addView(answer)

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

    private fun openAskPanel() {
        val b = binding ?: return
        val pane = askPane ?: return
        askMode = true
        askInput?.setText("")
        askAnswerText = ""
        askBusy = false
        renderAskPanel()
        askInput?.requestFocus()
        askInput?.setSelection(askInput?.text?.length ?: 0)
        pane.visibility = View.VISIBLE
        // 键盘要留着：面板自己不能打字，用户还得用下面的键盘输入问题
        RimeEngine.clearComposition()
        refreshCandidates()
    }

    private fun closeAskPanel() {
        askMode = false
        askInput?.setText("")
        askPane?.visibility = View.GONE
        // 面板里可能留下了未上屏的组合串，收起时一并清掉
        RimeEngine.clearComposition()
        refreshCandidates()
    }

    private fun renderAskPanel() {
        askInput?.hint = getString(R.string.ask_ai_hint)
        val hasAnswer = askAnswerText.isNotBlank()
        askAnswerView?.visibility = if (askBusy || hasAnswer) View.VISIBLE else View.GONE
        askAnswerView?.text = when {
            askBusy -> getString(R.string.ask_ai_thinking)
            hasAnswer -> askAnswerText
            else -> ""
        }
        askInsertRow?.visibility = if (hasAnswer) View.VISIBLE else View.GONE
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
            editable.delete(from - 1, from)
            edit.setSelection(from - 1)
        }
        renderAskPanel()
    }

    private fun sendAskQuestion() {
        if (askBusy) return
        val q = askInput?.text?.toString()?.trim().orEmpty()
        if (q.isEmpty()) {
            toast(getString(R.string.hw_empty))
            return
        }
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) {
            toast(getString(R.string.voice_need_provider))
            return
        }
        askBusy = true
        askAnswerText = ""
        renderAskPanel()
        scope.launch {
            val answer = withContext(Dispatchers.IO) {
                runCatching {
                    AiClient.chat(
                        provider,
                        "你是中文助手，回答简洁明确，不要客套话。",
                        q,
                        maxTokens = 500,
                        temperature = 0.6
                    ).trim()
                }.getOrNull()
            }
            askBusy = false
            if (answer.isNullOrBlank()) {
                toast(getString(R.string.voice_failed))
            } else {
                askAnswerText = answer
            }
            renderAskPanel()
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
        }, btnParams(1.6f))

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
                it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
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

    private fun toggleHandwriting(show: Boolean = hwPane?.visibility != View.VISIBLE) {
        val b = binding ?: return
        val pane = hwPane ?: return
        pane.visibility = if (show) View.VISIBLE else View.GONE
        updateHandwritingButton(show)
        b.keyboardPane.visibility = if (show) View.GONE else View.VISIBLE
        if (show) {
            candidateBar?.visibility = View.GONE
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
        val ak = Prefs.handwritingAk
        val sk = Prefs.handwritingSk
        if (ak.isBlank() || sk.isBlank()) {
            toast(getString(R.string.hw_need_key))
            return
        }
        hwRecognizing = true
        toast(getString(R.string.hw_recognizing))
        val bitmap = canvas.exportBitmap()
        scope.launch {
            val result = runCatching { BaiduOcr.recognize(ak, sk, bitmap) }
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
        // 键盘重建后是新的一套 view，展开状态跟着归零
        candidatesExpanded = false
        // 上下两行：上行是正在输入的编码，下行是候选字。
        // 放同一行时，编码一长候选字就没地方了（双拼打整句尤其明显）。
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(3), dp(6), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            visibility = View.GONE
        }
        preeditView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(pal.muted)
            maxLines = 1
            // 编码通常从左边开始敲，截断时保留右端更贴近当前输入
            ellipsize = TextUtils.TruncateAt.START
            setPadding(dp(2), 0, dp(2), dp(1))
            visibility = View.GONE
        }
        candidateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(candidateRowHeightDp)
            )
        }
        bar.addView(
            preeditView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        // 候选按内容宽度排，放不下就横向滚动。
        // 等分 6 份会把整句候选裁成两个字，看着是「今天」，点下去上屏一整句。
        val scroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(candidateRowHeightDp)
            )
        }
        scroll.addView(candidateRow)
        candidateScroll = scroll
        // 展开态：候选铺成多行网格（最多 expandRowsMax 行），一屏看十几个，不用翻页
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        expandRows = grid
        expandPanel = android.widget.ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            visibility = View.GONE
            addView(grid)
        }
        val rowWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(candidateRowHeightDp)
            )
        }
        val leftBtn = cursorButton("←", -1)
        val rightBtn = cursorButton("→", 1)
        rowWrap.addView(leftBtn)
        rowWrap.addView(rightBtn)
        cursorLeftBtn = leftBtn
        cursorRightBtn = rightBtn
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
        expandBtn = pageButton("⌄") { toggleExpand() }.apply { visibility = View.GONE }
        rowWrap.addView(expandBtn)
        pageRow = rowWrap
        bar.addView(scroll)
        bar.addView(expandPanel)
        bar.addView(rowWrap)
        candidateBar = bar
        val idx = b.kbColumn.indexOfChild(b.keyboardPane)
        b.kbColumn.addView(bar, if (idx >= 0) idx else b.kbColumn.childCount)
    }

    /** 展开/收起多行候选；只在有候选时有效。 */
    private fun toggleExpand() {
        if (!RimeEngine.isComposing()) return
        candidatesExpanded = !candidatesExpanded
        refreshCandidates()
    }

    /** 收起多行候选，回到单行横向滑动 */
    private fun hideExpand() {
        candidatesExpanded = false
        expandPanel?.visibility = View.GONE
        expandRows?.removeAllViews()
        candidateScroll?.visibility = View.VISIBLE
        expandBtn?.text = "⌄"
    }

    /**
     * 铺展开态的多行候选。
     * 一次取到跨页的候选，点任何一个都能直接上屏——所以要按绝对下标换算出
     * 「第几页第几个」，先翻到那页再选，不能直接把格内下标丢给 Rime。
     */
    private fun renderExpanded(comp: RimeEngine.Composition) {
        val panel = expandPanel ?: return
        val rows = expandRows ?: return
        val pageSize = comp.pageSize.coerceIn(1, 9)
        val want = pageSize * expandRowsMax
        var base = comp.pageNumber * pageSize
        var list = RimeEngine.candidatesFrom(base, want)
        if (list.isEmpty() && base > 0) {
            // 兜底：万一 JNI 把 startIndex 当页内下标，退回头部再取一次
            base = 0
            list = RimeEngine.candidatesFrom(0, want)
        }
        rows.removeAllViews()
        if (list.isEmpty()) {
            hideExpand()
            return
        }
        list.chunked(pageSize).forEachIndexed { rowIdx, chunk ->
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(candidateRowHeightDp)
                )
            }
            chunk.forEachIndexed { i, c ->
                line.addView(gridChip(c.text, base + rowIdx * pageSize + i))
            }
            // 末行不足一页时补空位，保证各列等宽对齐
            repeat(pageSize - chunk.size) {
                line.addView(
                    android.view.View(this),
                    LinearLayout.LayoutParams(0, dp(candidateRowHeightDp), 1f)
                )
            }
            rows.addView(line)
        }
        val lineCount = (list.size + pageSize - 1) / pageSize
        panel.layoutParams = (panel.layoutParams as LinearLayout.LayoutParams).apply {
            height = dp(candidateRowHeightDp) * lineCount.coerceAtMost(expandRowsMax)
        }
        panel.visibility = View.VISIBLE
    }

    /** 点展开区的候选：先翻到它所在的页，再按页内下标选 */
    private fun selectCandidateAt(absIndex: Int) {
        val comp = RimeEngine.composition() ?: return
        val pageSize = comp.pageSize.coerceIn(1, 9)
        val targetPage = absIndex / pageSize
        val inPage = absIndex % pageSize
        var guard = 0
        while (guard++ < 64) {
            val cur = RimeEngine.currentPage()
            if (cur == targetPage) break
            val moved = if (cur < targetPage) RimeEngine.pageNext() else RimeEngine.pagePrev()
            if (!moved) break
        }
        // 页码没翻到位就别选，否则会把别的候选顶上去
        if (RimeEngine.currentPage() == targetPage && RimeEngine.selectOnPage(inPage)) {
            RimeEngine.takeCommit()?.let { commit(it) }
        }
        hideExpand()
        refreshCandidates()
    }

    /** 展开区的一格：等宽等分，长候选末尾截断 */
    private fun gridChip(text: String, absIndex: Int): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTextColor(pal.onSurface)
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(4), 0, dp(4), 0)
        layoutParams = LinearLayout.LayoutParams(0, dp(candidateRowHeightDp), 1f)
        isClickable = true
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            selectCandidateAt(absIndex)
        }
    }

    private fun refreshCandidates(pageTurn: Boolean = false, forward: Boolean = true) {
        val bar = candidateBar ?: return
        val row = candidateRow ?: return
        val preedit = preeditView ?: return

        // 组合开始/结束时左下角要在 ⇧ 和 ; 之间切换，状态变了才重建键盘
        val wantSemi = keyboardVisible && chinese && !shift && RimeEngine.isComposing()
        if (wantSemi != semiSlotActive) {
            semiSlotActive = wantSemi
            renderKeyboard()
        }

        if (!keyboardVisible || !chinese || !RimeEngine.isReady) {
            bar.visibility = View.GONE
            return
        }

        // 长按删除提示：短暂占用编码行，优先级最高
        if (clearHintPending) {
            hideExpand()
            updatePageButtons(0, true, hasCandidates = false)
            preedit.text = getString(R.string.hint_long_press_delete)
            preedit.visibility = View.VISIBLE
            row.removeAllViews()
            layoutCandidateBar(bar, preedit, row)
            return
        }

        // 录音 / 识别中：编码行让给语音状态提示
        val vs = voiceStatus
        if (vs != null) {
            hideExpand()
            updatePageButtons(0, true, hasCandidates = false)
            preedit.text = vs
            preedit.visibility = View.VISIBLE
            row.removeAllViews()
            layoutCandidateBar(bar, preedit, row)
            return
        }

        val comp = RimeEngine.composition()
        val composing = comp != null && comp.preedit.isNotEmpty()
        if (composing && comp != null) {
            // 输入中：显示当前页候选（含翻页后的页），清掉联想
            val list = comp.candidates
            updatePageButtons(comp.pageNumber, comp.isLastPage, list.isNotEmpty())
            if (list.isEmpty()) {
                // 非法拼音（比如连打错键）也要把组合串显示出来，否则用户以为键盘没反应
                hideExpand()
                preedit.text = if (layout == Prefs.LAYOUT_QWERTY) comp.preedit else ""
                preedit.visibility = View.VISIBLE
                row.removeAllViews()
                layoutCandidateBar(bar, preedit, row)
                return
            }
            // 九宫格输入的是数字码，显示 6464 对用户没意义；
            // 用首个候选反推拼音（数字码吻合才显示），推不出来就留空
            val code = if (layout != Prefs.LAYOUT_QWERTY) {
                list.firstOrNull()?.let { PinyinGuess.guess(this, it.text, comp.preedit) }.orEmpty()
            } else {
                comp.preedit
            }
            preedit.text = code
            preedit.visibility = View.VISIBLE
            row.removeAllViews()
            // 自定义短语优先占位：命中编码就排在最前面，一点即上屏
            val phraseHits = PhraseStore.match(comp.preedit)
            phraseHits.forEach { p ->
                row.addView(phraseChip(p))
            }
            list.forEachIndexed { index, item ->
                row.addView(candidateChip(item.text, index, isPredict = false))
            }
            if (candidatesExpanded) {
                candidateScroll?.visibility = View.GONE
                renderExpanded(comp)
            } else {
                expandPanel?.visibility = View.GONE
                candidateScroll?.visibility = View.VISIBLE
            }
            if (pageTurn) {
                // 新一页从头看，再按翻页方向给一点位移，避免硬切
                candidateScroll?.scrollTo(0, 0)
                animatePageTurn(row, forward)
            }
            layoutCandidateBar(bar, preedit, row)
        } else if (predictList.isNotEmpty()) {
            hideExpand()
            updatePageButtons(0, true, false)
            // 上屏后：显示下文联想
            preedit.visibility = View.GONE
            row.removeAllViews()
            predictList.forEachIndexed { index, word ->
                row.addView(candidateChip(word, index, isPredict = true))
            }
            layoutCandidateBar(bar, preedit, row)
        } else {
            hideExpand()
            updatePageButtons(0, true, false)
            // 没有候选、没有联想就没东西可显示：整条收起，
            // 不能只隐藏候选文字，否则会留下空白行
            preedit.visibility = View.GONE
            row.removeAllViews()
            layoutCandidateBar(bar, preedit, row)
        }
    }

    /**
     * 统一决定候选栏的占位：只让真有内容的行参与布局。
     * 之前只切候选栏整体的显隐，编码行 / 候选行 / 按键行各自为空时仍按固定
     * 行高占位，上屏后就会看到候选区「空出一行，第二行左侧孤零零一个按钮」。
     */
    private fun layoutCandidateBar(bar: LinearLayout, preedit: TextView, row: LinearLayout) {
        val hasPreedit = preedit.visibility == View.VISIBLE && preedit.text.isNotBlank()
        val hasCandidates = row.childCount > 0 && !candidatesExpanded
        val buttons = pageRow
        val hasButtons = buttons != null && (0 until buttons.childCount)
            .any { buttons.getChildAt(it).visibility == View.VISIBLE }
        val hasExpand = candidatesExpanded && expandPanel?.visibility == View.VISIBLE

        preedit.visibility = if (hasPreedit) View.VISIBLE else View.GONE
        candidateScroll?.visibility = if (hasCandidates) View.VISIBLE else View.GONE
        buttons?.visibility = if (hasButtons) View.VISIBLE else View.GONE
        bar.visibility = if (hasPreedit || hasCandidates || hasButtons || hasExpand) {
            View.VISIBLE
        } else {
            View.GONE
        }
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
        // 展开成多行时不用翻页，箭头反而占地方
        val expanded = candidatesExpanded && hasCandidates
        prevPageBtn?.visibility = if (hasCandidates && page > 0 && !expanded) View.VISIBLE else View.GONE
        nextPageBtn?.visibility = if (hasCandidates && !isLastPage && !expanded) View.VISIBLE else View.GONE
        // 光标键在组合输入时才有意义；展开态要让位给网格，先把光标键收起来
        cursorLeftBtn?.visibility = if (hasCandidates && !expanded) View.VISIBLE else View.GONE
        cursorRightBtn?.visibility = if (hasCandidates && !expanded) View.VISIBLE else View.GONE
        // 展开键：只有一页时展开也没多出东西，所以第二页出现才给
        expandBtn?.visibility = if (hasCandidates && (!isLastPage || expanded)) View.VISIBLE else View.GONE
        expandBtn?.text = if (expanded) "⌃" else "⌄"
    }

    private fun candidateChip(text: String, index: Int, isPredict: Boolean): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(pal.onSurface)
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(dp(10), 0, dp(10), 0)
        // 按内容宽度排，长候选（整句）也完整显示，不再被等分挤压
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ).apply { minimumWidth = dp(52) }
        isClickable = true
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (isPredict) {
                // 联想候选：记录用户选择，再上屏
                val before = currentInputConnection?.getTextBeforeCursor(40, 0)?.toString()?.trim().orEmpty()
                if (before.isNotBlank()) PredictEngine.record(before, text)
                commit(text)
            } else if (RimeEngine.isComposing()) {
                // 拼音候选：Rime 上屏
                RimeEngine.selectOnPage(index)
                RimeEngine.takeCommit()?.let { t -> commit(t) }
            }
            refreshCandidates()
        }
    }

    /** 光标左右键：单击移一位，长按连续移动 */
    private fun cursorButton(label: String, step: Int): TextView =
        pageButton(label) { moveCursor(step) }.apply {
            setOnLongClickListener {
                startRepeatCursor(step)
                true
            }
            setOnTouchListener { _, event ->
                if (event.action == android.view.MotionEvent.ACTION_UP ||
                    event.action == android.view.MotionEvent.ACTION_CANCEL
                ) {
                    stopRepeatCursor()
                }
                false
            }
        }

    private fun startRepeatCursor(step: Int) {
        stopRepeatCursor()
        val task = object : Runnable {
            override fun run() {
                moveCursor(step)
                handler.postDelayed(this, 60)
            }
        }
        cursorRepeat = task
        handler.postDelayed(task, 350)
    }

    private fun stopRepeatCursor() {
        cursorRepeat?.let { handler.removeCallbacks(it) }
        cursorRepeat = null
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
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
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

    /** 编辑工具栏：全选 / 复制 / 粘贴 / 清空 */
    private fun showEditTools() {
        val b = binding ?: return
        openPanel(b, getString(R.string.tools_title))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            getString(R.string.tools_select_all) to { selectAllText() },
            getString(R.string.tools_copy) to { copySelection() },
            getString(R.string.tools_paste) to { pasteFromClipboard() },
            getString(R.string.tools_clear) to { clearAllText() }
        )
        // 撤销上屏：3 秒内有效，过期就不列出来，免得点了没反应
        if (canUndoNow()) {
            actions.add(getString(R.string.tools_undo) to { undoLastCommit() })
        }
        actions.forEach { (label, action) ->
            row.addView(toolButton(label) {
                // 先关面板再执行：面板显示期间输入法被视为失焦，
                // getExtractedText / deleteSurroundingText 会失效
                closePanel()
                handler.postDelayed({ action() }, 350)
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
                closePanel()
                handler.postDelayed({ aiRewrite(ask) }, 350)
            })
        }
        b.panelContent.addView(aiRow)

        // 问一下 AI：直接把输入框当聊天用，不切应用
        val askRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }
        askRow.addView(toolButton(getString(R.string.ask_ai_entry)) {
            closePanel()
            handler.postDelayed({ openAskPanel() }, 350)
        })
        b.panelContent.addView(askRow)
        b.panelContent.addView(
            panelText(getString(R.string.ask_ai_entry_hint), pal.muted, 11f).apply {
                setPadding(dp(2), dp(6), dp(2), 0)
            }
        )

        // 剪贴板历史
        val history = ClipHistory.all()
        b.panelContent.addView(
            panelText(
                getString(R.string.tools_clip_history),
                pal.muted, 11f
            ).apply { setPadding(0, dp(14), 0, dp(6)) }
        )
        if (history.isEmpty()) {
            b.panelContent.addView(panelText(getString(R.string.tools_empty_clip), pal.muted, 12f))
        } else {
            history.forEach { text ->
                b.panelContent.addView(clipRow(text))
            }
        }
    }

    /** 剪贴板历史条目：点击即粘贴，长按删除该条 */
    private fun clipRow(text: String): TextView = TextView(this).apply {
        val preview = text.replace("\n", " ").take(60)
        this.text = if (text.length > 60) "$preview…" else preview
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(pal.onSurface)
        background = SkinDrawables.key(pal)
        setPadding(dp(10), dp(9), dp(10), dp(9))
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(4) }

        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            closePanel()
            handler.postDelayed({
                currentInputConnection?.commitText(text, 1)
            }, 350)
        }
        setOnLongClickListener {
            ClipHistory.remove(text)
            showEditTools()
            true
        }
    }

    /**
     * 问一下 AI：弹窗提问，回答可直接插入输入框。
     * 面向「不想为了问一句话切到别的 App」的场景。
     */
    private fun showAskAi() {
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) {
            toast(getString(R.string.voice_need_provider))
            return
        }
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.ask_ai_hint)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        wrap.addView(
            panelText(getString(R.string.ask_ai_dialog_hint), pal.muted, 12f).apply {
                setPadding(0, 0, 0, dp(8))
            }
        )
        wrap.addView(input)

        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ask_ai_title)
            .setView(wrap)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.ask_ai_send) { _, _ ->
                val q = input.text.toString().trim()
                if (q.isNotEmpty()) askAi(q, provider)
            }
            .show()
    }

    private fun askAi(question: String, provider: com.aiime.keyboard.data.Provider) {
        toast(getString(R.string.ask_ai_thinking))
        scope.launch {
            val answer = withContext(Dispatchers.IO) {
                runCatching {
                    AiClient.chat(
                        provider,
                        "你是中文助手，回答简洁明确，不要客套话。",
                        question,
                        maxTokens = 500,
                        temperature = 0.6
                    ).trim()
                }.getOrNull()
            }
            if (answer.isNullOrBlank()) {
                toast(getString(R.string.voice_failed))
                return@launch
            }
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this@AiImeService)
                .setTitle(R.string.ask_ai_answer)
                .setMessage(answer)
                .setNegativeButton(R.string.dialog_close, null)
                .setPositiveButton(R.string.ask_ai_insert) { _, _ ->
                    currentInputConnection?.commitText(answer, 1)
                }
                .show()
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
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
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
                setOnClickListener {
                    RimeEngine.selectSchema(id)
                    // 方案可能把布局带成全键盘（例如从九宫格切到双拼），立刻跟进
                    layout = Prefs.keyboardLayout
                    closePanel()
                    renderKeyboard()
                    refreshCandidates()
                    toast(getString(R.string.schema_switched, name))
                }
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
        b.btnKeyboard.text = getString(
            if (keyboardVisible) R.string.kb_mode_suggest else R.string.kb_mode_keys
        )
        Diag.d("updateMode keyboardVisible=$keyboardVisible page=$page h=${b.root.height}")
        if (keyboardVisible) renderKeyboard()
        refreshCandidates()
    }

    // endregion

    // region 顶部状态

    private fun onContextChanged(ctx: ScreenContext?) {
        updateContextBar()
        if (!isVisible || ctx == null || generating) return
        if (!Prefs.autoSuggest) return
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
    private fun contextPlaceholderHint(): String = getString(
        if (accessibilityOn()) R.string.kb_need_context_body else R.string.kb_need_accessibility_body
    )

    private fun openAccessibilitySettings() {
        runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { toast(getString(R.string.kb_need_accessibility_body)) }
    }

    /** 没开无障碍时，点状态栏先去开权限；开了才展开已读内容 */
    private fun openContextOrAccessibility() {
        if (!accessibilityOn() && ScreenContextStore.current == null) openAccessibilitySettings() else showContextPanel()
    }

    private fun updateContextBar() {
        val b = binding ?: return
        val ctx = ScreenContextStore.current
        b.ctxText.text = when {
            ctx == null -> contextBarHint()
            ctx.lines.isEmpty() -> ctx.appLabel
            else -> "${ctx.appLabel} · ${ctx.lastLine.take(18)}"
        }
    }

    private fun updateAccountBar() {
        val b = binding ?: return
        val provider = Prefs.activeProvider()
        val body = when {
            provider == null -> getString(R.string.kb_model_unset)
            !provider.ready -> getString(R.string.kb_model_unset)
            else -> {
                val balance = AccountCache.get(provider.id)?.balanceText
                if (balance.isNullOrBlank()) provider.name else "${provider.name} $balance"
            }
        }
        // 前缀只淡化颜色，字号与模型名一致
        val prefix = getString(R.string.kb_model_prefix)
        b.accText.text = android.text.SpannableStringBuilder().apply {
            append(prefix)
            val end = length
            append(body)
            setSpan(
                android.text.style.ForegroundColorSpan(pal.muted), 0, end,
                android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        b.accText.typeface = if (provider == null || !provider.ready) {
            android.graphics.Typeface.DEFAULT_BOLD
        } else {
            android.graphics.Typeface.DEFAULT
        }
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

    private fun showContextPanel() {
        val b = binding ?: return
        val ctx = ScreenContextStore.current
        openPanel(b, getString(R.string.kb_context_title))
        if (ctx == null) {
            if (!accessibilityOn()) {
                b.panelContent.addView(
                    panelText(getString(R.string.kb_context_no_acc), pal.accent, 12.5f).apply {
                        setPadding(0, dp(4), 0, dp(8))
                        setOnClickListener { openAccessibilitySettings() }
                    }
                )
            } else {
                b.panelContent.addView(panelText(getString(R.string.kb_context_idle), pal.muted, 12f))
            }
            b.panelContent.addView(
                panelText(getString(R.string.kb_context_note), pal.muted, 11f)
                    .apply { setPadding(0, dp(12), 0, 0) }
            )
            return
        }
        b.panelContent.addView(
            panelText("${ctx.appLabel} · ${ctx.lines.size} 行 · ${ctx.packageName}", pal.muted, 11f)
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
                    if (provider.ready && ScreenContextStore.current != null) generate(manual = true) else showPlaceholder(getString(R.string.kb_need_provider))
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
                    !provider.ready -> "待配置"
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
                openSettings()
            }
        })
    }

    private fun openPanel(b: ViewKeyboardBinding, title: String) {
        b.panelTitle.text = title
        b.panelContent.removeAllViews()
        b.panel.visibility = View.VISIBLE
    }

    private fun closePanel() {
        binding?.panel?.visibility = View.GONE
    }

    private fun panelText(text: String, color: Int, size: Float): TextView = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun openSettings() {
        val intent = Intent(this, SettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    // endregion
}
