package com.aiime.keyboard.ime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.MotionEvent
import android.view.View
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import android.view.inputmethod.InputConnection
import androidx.core.content.ContextCompat
import com.aiime.keyboard.Diag
import com.aiime.keyboard.R
import com.aiime.keyboard.SETTINGS_ANCHOR_MODEL
import com.aiime.keyboard.SETTINGS_ANCHOR_VOICE
import com.aiime.keyboard.ai.AiClient
import com.aiime.keyboard.ai.AppScene
import com.aiime.keyboard.ai.AsrClient
import com.aiime.keyboard.ai.OfflineAsr
import com.aiime.keyboard.ai.ReplyEngine
import com.aiime.keyboard.ai.ScenePolicy
import com.aiime.keyboard.ai.VoiceRecorder
import com.aiime.keyboard.ai.VoiceHotWords
import com.aiime.keyboard.context.ScreenContextStore
import com.aiime.keyboard.data.PredictMemory
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.VoiceText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 语音输入：录音、分段识别、边说边出字、说完自动收尾，以及收尾后的纠错候选与标点整理。
 *
 * 从 [AiImeService] 搬出来的原因：这条链路自己有一整套状态机（录音/识别/错误提示窗口/
 * 静音计时/纠错文本），和键盘绘制、候选栏没有任何耦合，只通过编码行一行文字和宿主
 * 输入框交互。搬出来之后改语音不用再担心碰坏键盘布局。
 *
 * 上屏落点、撤销、指令执行仍在服务里，通过 [Host] 回调，保证「面板里打字」和
 * 「面板里说话」走同一条路径。
 */
class VoiceController(private val host: Host) {

    interface Host {
        fun context(): Context
        val scope: CoroutineScope
        fun toast(text: String)
        fun string(id: Int, vararg args: Any): String
        fun openSettings(scrollTo: String)

        /** 键盘此刻是否展开：收起时不要动候选栏视图 */
        fun keyboardVisible(): Boolean

        /** 在候选栏编码行显示一行状态（波形 / 正在识别 / 报错） */
        fun showStatusLine(text: String)
        fun refreshCandidates()
        fun commit(text: String)
        fun sendEnter()
        fun clearAllText()
        fun undoLastCommit()

        /** 光标是否在问 AI 面板的输入框里（决定语音写到哪） */
        fun editingInPanel(): Boolean
        fun insertIntoAskInput(text: String)

        /** 面板输入框的全文与光标位置 */
        fun askText(): String?
        fun askCursor(): Int

        /** 面板输入框里把光标左侧 len 个字符换成 text；返回是否替换成功 */
        fun replaceInAskInput(len: Int, text: String): Boolean
        fun renderAskPanel()
        fun inputConnection(): InputConnection?

        /** 麦克风图标，录音/识别时换色 */
        fun voiceIcon(): TextView?
        fun accentColor(): Int
        fun mutedColor(): Int
    }

    companion object {
        /** 错误提示展示时长：占着候选栏太久会挡住打字，2 秒够读完原因 */
        private const val VOICE_ERROR_SHOW_MS = 2_000L

        /** 说完停顿这么久就自动收尾上屏 */
        private const val VOICE_END_SILENCE_MS = 2_200L

        /** 说话音量下限；实测本机归一化音量说话时约 2e-4 ~ 5e-3，阈值必须按这个量级设 */
        private const val VOICE_SPEAK_LEVEL = 4e-4f

        /** 低于这个值算停顿 */
        private const val VOICE_QUIET_LEVEL = 3e-4f

        /** 分段最短时长：太碎的段模型缺上下文，容易吞字 */
        private const val VOICE_CHUNK_MIN_MS = 1_200L

        /** 连续静音超过这么久才算「这句说完了」，比按瞬时音量判定可靠 */
        private const val VOICE_CHUNK_PAUSE_MS = 600L

        /**
         * 一直不停顿时的硬切上限。SenseVoice 是非自回归解码，10 秒一段也就几百毫秒，
         * 拉长上限能明显减少「切在词中间」造成的错字。
         */
        private const val VOICE_CHUNK_MAX_MS = 10_000L

        /** 音量柱状图字符，从静音到最大 */
        private const val VOICE_BARS = "▁▂▃▄▅▆▇█"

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

    private val handler = Handler(Looper.getMainLooper())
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

    /**
     * 语音成稿备选：说完一句准备发出去的话，给 2~3 条更得体的说法。
     * 和 [voiceFix] 互斥（同一行放不下两组），优先显示备选。
     */
    private var voiceAlts: List<String> = emptyList()

    /** 当前语音状态文本；候选栏渲染时读它决定编码行显示什么 */
    val status: String? get() = voiceStatus

    /** 待用户确认的 AI 纠正版；null 表示没有建议 */
    val fix: String? get() = voiceFix

    /** 待用户挑选的改写版；空表示没有 */
    val alts: List<String> get() = voiceAlts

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
                        finish()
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

    /** 只刷新编码行，不重建候选，避免每 200ms 抖动 */
    private fun applyVoiceStatus() {
        val text = voiceStatus ?: return
        // 候选栏没建好（或键盘已收起）就别动，避免在无视图状态下切层
        if (!host.keyboardVisible()) return
        host.showStatusLine(text)
    }

    /** 收起键盘/销毁时把状态行清干净 */
    fun clearStatus() {
        handler.removeCallbacks(voiceTick)
        voiceStatus = null
    }

    fun toggle() {
        if (recognizing) {
            host.toast(host.string(R.string.voice_recognizing))
            return
        }
        if (recorder.isRecording) {
            finish()
            return
        }
        start()
    }

    /** 开始一轮语音输入；权限/服务未就绪时给出提示并返回 false */
    private fun start(): Boolean {
        if (recognizing || recorder.isRecording) return false
        if (ContextCompat.checkSelfPermission(
                host.context(), Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            host.toast(host.string(R.string.voice_need_permission))
            openAppSettings()
            return false
        }
        if (Prefs.asrEngine == Prefs.ASR_ENGINE_OFFLINE) {
            // 离线这条路不需要任何账号/Key：只需要模型已经下载好
            if (!OfflineAsr.isReady(host.context())) {
                host.toast(host.string(R.string.voice_offline_need_model))
                host.openSettings(SETTINGS_ANCHOR_VOICE)
                return false
            }
        } else {
            if (Prefs.activeProvider()?.ready != true) {
                host.toast(host.string(R.string.voice_need_provider))
                // 账号都不可用：去「模型服务」区块补账号，语音区块里没有添加入口
                host.openSettings(SETTINGS_ANCHOR_MODEL)
                return false
            }
            // 账号能聊天 ≠ 能转写：DeepSeek / Kimi 这类只有文本模型，得先把语音模型配上
            if (Prefs.asrProvider() == null) {
                val who = Prefs.activeProvider()?.name.orEmpty()
                host.toast(host.string(R.string.voice_need_asr_model, who))
                // 缺的是语音模型：落到「语音输入」区块，那有语音模型行 + 缺配提示
                host.openSettings(SETTINGS_ANCHOR_VOICE)
                return false
            }
        }
        if (!recorder.start()) {
            host.toast(host.string(R.string.voice_record_failed))
            return false
        }
        updateVoiceIcon()
        voiceChars = 0
        voiceFix = null
        voiceAlts = emptyList()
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
     * 空格长按说话：按下即开录，松手上屏（对标豆包输入法的「空格按住说话」）。
     * 语音入口从「点麦克风 → 看面板 → 说话」压成一个动作，聊天时不用离开打字的手指。
     *
     * @return 是否真的开始录音；权限/账号没配好时返回 false，空格照旧出空格
     */
    fun startHold(): Boolean {
        if (recognizing) return false
        // 没配语音时保持「空格就是空格」：这里不去跳设置页。
        // 打字时按住空格多停半秒很常见，为此弹走一个设置页会非常烦人。
        if (ContextCompat.checkSelfPermission(
                host.context(), Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) return false

        if (Prefs.asrEngine == Prefs.ASR_ENGINE_OFFLINE) {
            if (!OfflineAsr.isReady(host.context())) return false
        } else {
            if (Prefs.activeProvider()?.ready != true) return false
            if (Prefs.asrProvider() == null) return false
        }

        if (recorder.isRecording) {
            holdActive = true
            return true
        }
        holdActive = start()
        return holdActive
    }

    /** 松手：结束本轮录音，走和麦克风一样的收尾流程 */
    fun endHold() {
        if (!holdActive) return
        holdActive = false
        if (recorder.isRecording) finish()
    }

    /** 空格键此刻是否该走「按住说话」而不是拖光标 */
    fun holdTalkAvailable(): Boolean = Prefs.spaceHoldTalk

    /**
     * 麦克风「按住说话」：按住 180ms 进入对讲模式，松手即结束；
     * 短按仍走原来的点击切换（点击开始 → 点击结束），两种习惯都支持。
     */
    fun setupHoldGesture(btn: View) {
        val holdStart = Runnable {
            if (start()) holdActive = true
        }
        btn.setOnTouchListener { v, e ->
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
                        if (recorder.isRecording) finish()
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
     * 录音期间的分段循环：攒够一小段（且确实说完了一句）就送去识别，
     * 结果直接追加到输入框，实现「边说边出字」。
     *
     * 切段规则改动过一版：以前是「满 1.8 秒后碰到一次瞬时静音就切」，
     * 说话中的换气、辅音间隙都会误判成停顿，段被切在词中间，识别就错字。
     * 现在改成「连续静音 0.6 秒才算说完 + 每段至少 1.2 秒 + 10 秒硬切」。
     */
    private fun startChunkLoop() {
        voiceJob?.cancel()
        voiceJob = host.scope.launch(Dispatchers.IO) {
            var lastCutAt = System.currentTimeMillis()
            var lastLoudAt = lastCutAt
            while (recorder.isRecording) {
                delay(120)
                val now = System.currentTimeMillis()
                if (recorder.level >= VOICE_QUIET_LEVEL) lastLoudAt = now
                val chunkMs = now - lastCutAt
                val pauseMs = now - lastLoudAt
                val saidOneSentence = chunkMs >= VOICE_CHUNK_MIN_MS && pauseMs >= VOICE_CHUNK_PAUSE_MS
                if (saidOneSentence || chunkMs >= VOICE_CHUNK_MAX_MS) {
                    lastCutAt = now
                    lastLoudAt = now
                    recorder.takeChunk()?.let { pcm ->
                        Diag.d("voice chunk ${pcm.size / 32}ms (${if (saidOneSentence) "停顿" else "超时"})")
                        transcribeChunk(pcm)
                    }
                }
            }
        }
    }

    /** 识别一小段 PCM 并追加上屏；用 Mutex 保证多段之间顺序不乱 */
    private suspend fun transcribeChunk(pcm: ByteArray) {
        val offline = Prefs.asrEngine == Prefs.ASR_ENGINE_OFFLINE
        val provider = if (offline) null else Prefs.asrProvider()
        if (!offline && provider == null) {
            val active = Prefs.activeProvider()
            showVoiceError(
                if (active?.ready != true) "没有可用的 AI 服务，请到设置里配置"
                else "语音识别模型未配置，请到设置里配置后再用"
            )
            return
        }
        asrMutex.withLock {
            val result = runCatching {
                if (offline) {
                    val raw = OfflineAsr.transcribe(host.context(), pcm)
                    // 热词纠错：同音错字按「自己常打的词」掰回来，只动整词同音的片段
                    if (Prefs.voiceHotWordFix && raw.isNotBlank()) {
                        VoiceHotWords.correct(
                            host.context(), raw, PredictMemory.hotWords(30, minCount = 2)
                        )
                    } else raw
                } else {
                    AsrClient.transcribe(
                        provider!!,
                        VoiceRecorder.toWav(pcm),
                        PredictMemory.hotWords(30),
                        Prefs.voiceLanguage
                    )
                }
            }
            val text = result.getOrNull()
            if (!text.isNullOrBlank()) {
                // 「原话」档连「嗯、啊」都不动：用户要的就是逐字稿
                val base = VoiceText.stripEmoji(text).trim()
                val cleaned = if (Prefs.voiceLevel == Prefs.VOICE_LEVEL_RAW) base
                else VoiceText.stripFillers(base)
                withContext(Dispatchers.Main) {
                    // 先判整句指令（「换行」这类），再做标点词替换
                    if (!tryVoiceCommand(cleaned)) {
                        val styled = VoiceText.applySpokenPunct(cleaned)
                        if (VoiceText.isMeaningful(styled)) appendVoiceText(styled)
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
                    host.refreshCandidates()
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
        val cmd = VoiceText.commandOf(text) ?: return false
        Diag.d("voice command: $cmd")
        when (cmd) {
            "ENTER" -> host.sendEnter()
            "SPACE" -> host.commit(" ")
            "CLEAR" -> host.clearAllText()
            "UNDO" -> host.undoLastCommit()
        }
        return true
    }

    /**
     * 语音写字的落点：问 AI 面板开着时写进面板输入框，否则写进宿主 App。
     *
     * 面板里键盘打字本来就走 commit() → insertIntoAskInput()，语音必须跟它一致；
     * 之前这里直接 commitText 到 currentInputConnection，光标明明在面板输入框里，
     * 文字却跑到微信等宿主输入框，就是因为漏了这个分支。
     */
    private fun commitVoice(text: String) {
        if (host.editingInPanel()) host.insertIntoAskInput(text)
        else host.inputConnection()?.commitText(text, 1)
    }

    /** 取当前编辑目标的全文与光标位置；面板与宿主的差异都收在这里 */
    private fun voiceTarget(): Pair<String, Int>? {
        if (host.editingInPanel()) {
            val t = host.askText() ?: return null
            val cur = host.askCursor().coerceIn(0, t.length)
            return t to cur
        }
        val ic = host.inputConnection() ?: return null
        val et = runCatching {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull() ?: return null
        val full = et.text?.toString().orEmpty()
        val cur = if (et.selectionEnd in 1..full.length) et.selectionEnd else full.length
        return full to cur
    }

    /** 把光标左侧 len 个字符替换成 text；返回是否真的替换了 */
    private fun replaceBeforeCursor(len: Int, text: String): Boolean {
        if (host.editingInPanel()) return host.replaceInAskInput(len, text)
        val ic = host.inputConnection() ?: return false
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

    /** 跳系统「应用信息」页开录音权限；只在权限被拒时用 */
    private fun openAppSettings() {
        runCatching {
            val ctx = host.context()
            ctx.startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", ctx.packageName, null)
                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /** 停止录音 → 识别最后一段 → 收尾 */
    fun finish() {
        handler.removeCallbacks(autoStopVoice)
        handler.removeCallbacks(voiceTick)
        val tail = recorder.stop()
        updateVoiceIcon()
        recognizing = true
        voiceDots = 0
        handler.post(voiceTick)
        host.scope.launch {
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
                clearStatus()
                host.refreshCandidates()
                Diag.d("voice finish: chars=$voiceChars, status cleared")
            }
            val produced = voiceChars
            if (produced == 0) {
                // 有明确失败原因（余额不足 / Key 无效 / 超时…）就照实说，
                // 别用「没听清」盖掉——用户会以为是自己没说话
                host.toast(lastAsrError ?: host.string(R.string.voice_no_result))
                clearStatus()
                return@launch
            }
            // 标点/翻译是锦上添花，放到状态复位之后再做，且限时，
            // 不能因为它慢就把键盘锁在「正在识别」。
            val scene = currentScene()
            val autoSend = Prefs.voiceAutoSend && !host.editingInPanel() &&
                (ScreenContextStore.current?.isChat == true ||
                    ScenePolicy.allowsAutoSend(scene))
            withTimeoutOrNull(12_000) {
                if (Prefs.voiceTranslateEnabled) {
                    translateVoicePass()
                } else {
                    // 说了算：整理后直接替换原文，再交给下面的自动发送；
                    // 没开自动发送就把整理版挂成候选，用户自己决定要不要换
                    polishPass(autoApply = autoSend)
                    if (!autoSend) offerAlternatives(scene)
                }
            }
            if (autoSend && voiceChars > 0) {
                Diag.d("voice auto send")
                host.sendEnter()
            }
        }
    }

    /** 当前界面属于哪类场景：读屏的包名 + 应用名，读不到就算通用。 */
    private fun currentScene(): AppScene {
        val ctx = ScreenContextStore.current
        return ScenePolicy.of(ctx?.packageName, ctx?.appLabel)
    }

    /**
     * 语音整理：按「原话 / 标准 / 精简」整理本段语音。
     *
     * 不自动改写是默认行为（对标微信输入法的纠错候选）：AI 偶尔会自作主张，
     * 让用户点一下才替换，最坏情况只是没点。开了「说完直接发送」才就地替换——
     * 那条路径上用户已经表达过「说完就发」，中间停下来问一次反而打断。
     */
    private suspend fun polishPass(autoApply: Boolean) {
        if (Prefs.voiceLevel == Prefs.VOICE_LEVEL_RAW) return
        // 用户把「语音纠错候选」关掉 = 不想让模型碰识别结果；自动发送那条路例外，
        // 因为那里已经没有「点一下才替换」的机会，整理是发送前的必要一步
        if (!autoApply && !Prefs.voiceFixSuggest) return
        val raw = voiceCommitted.toString()
        if (raw.length < 4) return
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) return

        val fixed = withContext(Dispatchers.IO) {
            runCatching { ReplyEngine.polish(provider, raw, Prefs.voiceLevel) }.getOrNull()
        } ?: return

        if (fixed.isEmpty() || fixed == raw) return
        // 长度突变说明模型在自由发挥，宁可不用
        if (fixed.length > raw.length * 2 + 20 || fixed.length < raw.length / 3) {
            Diag.d("voice polish skipped: raw=${raw.length} fixed=${fixed.length}")
            return
        }
        if (autoApply) {
            applyFix(fixed)
            return
        }
        voiceFix = fixed
        Diag.d("voice polish ready: ${raw.length} -> ${fixed.length}")
        host.refreshCandidates()
    }

    /**
     * 语音成稿备选：用户刚说了一句要发出去的话，给几条更得体的写法。
     * 只在聊天/社交场景出——在终端里给「更客气一点的说法」纯属添乱。
     */
    private suspend fun offerAlternatives(scene: AppScene) {
        if (!Prefs.voiceReplyAlt) return
        if (scene != AppScene.CHAT && scene != AppScene.SOCIAL && scene != AppScene.OTHER) return
        val raw = voiceCommitted.toString()
        if (raw.length < 4) return
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) return

        val list = withContext(Dispatchers.IO) {
            runCatching { ReplyEngine.alternatives(provider, raw, scene, 3) }.getOrNull()
        } ?: return
        val cleaned = list
            .map { it.trim().trim('"', '“', '”') }
            .filter { it.isNotBlank() && it != raw && it.length <= raw.length * 2 + 20 }
            .distinct()
            .take(3)
        if (cleaned.isEmpty()) return
        voiceAlts = cleaned
        // 备选比单一的「整理版」更有用，同一行让位给它
        voiceFix = null
        Diag.d("voice alts: ${cleaned.joinToString(" | ").take(120)}")
        host.refreshCandidates()
    }

    /** 选用一条备选：整段替换，并把其余备选收起来 */
    fun applyAlt(text: String) {
        voiceAlts = emptyList()
        applyFix(text)
    }

    /** 用户开始打字：语音建议已经过期，收起来，别在下次上屏后又冒出来 */
    fun notifyUserTyped() {
        var dirty = false
        if (voiceFix != null) {
            voiceFix = null
            dirty = true
        }
        if (voiceAlts.isNotEmpty()) {
            voiceAlts = emptyList()
            dirty = true
        }
        if (dirty) host.refreshCandidates()
    }

    /** 应用纠错建议：只在原文没被用户改动过时才替换 */
    fun applyFix(fix: String) {
        val raw = voiceCommitted.toString()
        voiceFix = null
        if (raw.isEmpty()) {
            host.refreshCandidates()
            return
        }
        val (full, cursor) = voiceTarget() ?: run {
            host.refreshCandidates()
            return
        }
        if (cursor < raw.length || full.length < cursor) {
            host.refreshCandidates()
            return
        }
        if (full.substring(cursor - raw.length, cursor) != raw) {
            host.toast(host.string(R.string.voice_fix_skipped))
            host.refreshCandidates()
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
        host.refreshCandidates()
    }

    /** 放弃纠错建议（用户点「保留原文」） */
    fun dropFix() {
        voiceFix = null
    }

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

    /**
     * 整段标点修正：把本轮语音上屏的文字交给 LLM 整理标点，再原位置替换。
     *
     * 为什么放在结束后而不是每段实时做：
     * 分段识别时每段只有半句，缺乏上下文，实时加标点既慢又不准；
     * 等整段说完再处理，模型能看到完整语义，质量高得多。
     */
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
        if (recorder.isRecording) finish()
    }

    private fun updateVoiceIcon() {
        val icon = host.voiceIcon() ?: return
        val active = recorder.isRecording || recognizing
        icon.setTextColor(if (active) host.accentColor() else host.mutedColor())
    }

    /**
     * 面板里的撤销：面板内容不受 undoText 管理，语音指令「撤销」只能按已上屏的语音文本回退。
     * 调用前宿主已确认光标在面板输入框里。
     */
    fun undoInPanel() {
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
    }

    /** 服务销毁：停录音、停回调、取消识别协程 */
    fun destroy() {
        handler.removeCallbacks(autoStopVoice)
        handler.removeCallbacks(voiceTick)
        handler.removeCallbacksAndMessages(null)
        voiceJob?.cancel()
        runCatching { recorder.cancel() }
    }
}
