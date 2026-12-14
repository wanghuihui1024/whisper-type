package com.aiime.keyboard.ime

import android.content.Context
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.aiime.keyboard.R
import com.aiime.keyboard.ai.AiClient
import com.aiime.keyboard.ai.AiMemory
import com.aiime.keyboard.ai.AiTurn
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.Provider
import com.aiime.keyboard.theme.SkinPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「问一下 AI」的流式回答面板：思考过程 + 正文边收边显示，答完给「插入 / 关闭」。
 *
 * 从 [AiImeService] 搬出来的原因：这一块只往工具面板的内容区里画文字，不碰键盘、候选栏和语音；
 * 附图的选中态是两个提问面板共用的，所以图片本身仍由服务持有，这里通过 [Host] 读写。
 */
class AskStreamPanel(
    private val host: Host,
    private val scope: CoroutineScope
) {

    interface Host {
        val palette: SkinPalette
        fun context(): Context
        fun dp(v: Int): Int
        fun string(id: Int, vararg args: Any): String
        fun color(id: Int): Int
        fun toast(text: String)
        fun text(text: String, color: Int, sizeSp: Float): TextView
        /** 打开满屏面板（回答可能很长，不跟内容收） */
        fun open(title: String)
        fun content(): LinearLayout?
        fun close()
        /** 等分键（插入 / 关闭） */
        fun button(label: String, onClick: () -> Unit): TextView
        /** 顶部行里的小键（附图 +/✓），宽高固定 */
        fun miniButton(label: String, onClick: () -> Unit): TextView
        /** 当前是否已选好一张图（base64 data URL） */
        fun attachedImage(): String?
        fun clearImage(silent: Boolean)
        fun startImagePick()
        /** 关面板后把答案插回宿主输入框（面板显示期间输入法失焦） */
        fun insertAnswer(question: String, answer: String)
        /** 主线程投递（流式节流渲染） */
        fun post(block: () -> Unit)
        /** 等滚动视图量完高度再执行（贴底滚动） */
        fun postScroll(block: () -> Unit)
        fun scrollTo(y: Int)
        fun contentHeight(): Int
        fun scrollHeight(): Int
    }

    /** 流式回答面板里两个会持续变长的文本：思考过程（灰）+ 正文 */
    private var thinkView: TextView? = null
    private var bodyView: TextView? = null

    /** 思考区当前是否为展开状态（答完默认收起，避免几千字推理把正文挤到屏幕外） */
    private var thinkExpanded = false

    /** 当前这次提问的协程；切换思考模式时要先取消旧的 */
    private var job: Job? = null

    /** 底部 插入/关闭 那一行，重发前要清掉 */
    private var actionRow: LinearLayout? = null

    /** 顶部「图片 +」键，选好图后要变成「图片 ✓」 */
    private var imageButton: TextView? = null

    /** 最近一次提问：相册回图后要拿它自动重发 */
    private var question = ""
    private var provider: Provider? = null

    fun lastQuestion(): String = question
    fun lastProvider(): Provider? = provider

    /** 相册回图后按原问题重发一次（图片状态在服务侧，这里只负责重跑流式） */
    fun resend(q: String, p: Provider) = startAsk(q, p, resend = true)

    /**
     * 问一下 AI：流式接收，边收边显示。
     *
     * 开思考时（[Prefs.askShowThinking]）先实时滚动模型的推理文字，再显示正文；
     * 关思考时直接逐字吐答案。两种都有「在动」的观感，不会像点了没反应。
     */
    fun show(q: String, p: Provider) {
        host.open(host.string(R.string.ask_ai_title))
        val content = host.content() ?: return

        // 顶部开关：随时切换思考模式，切换后立刻用新设置重发一次
        val switchRow = LinearLayout(host.context()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, host.dp(6))
        }
        switchRow.addView(
            host.text(host.string(R.string.ask_thinking_switch), host.palette.onSurface, 12.5f),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val thinkingSwitch = android.widget.Switch(host.context()).apply {
            isChecked = Prefs.askShowThinking
            setOnCheckedChangeListener { _, checked ->
                Prefs.askShowThinking = checked
                // 设置变了就重新问一遍，不然用户会觉得开关没生效
                // resend=true：同一个问题的第二次发送，不要再往记忆里记一遍
                startAsk(q, p, resend = true)
            }
        }
        switchRow.addView(thinkingSwitch)
        // 附图入口：宿主输入框里的文字 + 相册图片一起发；图片回来后自动重发
        imageButton = host.miniButton(host.string(R.string.ask_ai_image) + " +") {
            host.startImagePick()
        }
        switchRow.addView(imageButton)
        content.addView(switchRow)

        // 有记忆时才出现：一键扔掉上文，避免旧话题污染新问题
        val clearRow = host.text(
            host.string(R.string.ask_ai_ctx_reset),
            host.palette.accent, 11.5f
        ).apply {
            setPadding(0, 0, 0, host.dp(4))
            visibility = if (AiMemory.userTurns() > 0) View.VISIBLE else View.GONE
            setOnClickListener {
                AiMemory.clear()
                visibility = View.GONE
                host.toast(host.string(R.string.ask_ai_ctx_cleared))
            }
        }
        content.addView(clearRow)

        thinkView = TextView(host.context()).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(host.color(R.color.muted))
            setLineSpacing(host.dp(2).toFloat(), 1f)
            visibility = View.GONE
            setOnClickListener { toggleThink() }
        }
        bodyView = TextView(host.context()).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(host.color(R.color.on_surface))
            setLineSpacing(host.dp(2).toFloat(), 1f)
        }
        content.addView(thinkView)
        content.addView(bodyView)
        refreshImageButton()

        startAsk(q, p)
    }

    /** 发起（或按新设置重发）一次提问；旧请求先取消。
     *  @param resend true 表示同一个问题的重发（如切换思考开关），不重复记账 */
    private fun startAsk(q: String, p: Provider, resend: Boolean = false) {
        question = q
        provider = p
        job?.cancel()
        actionRow?.let { (it.parent as? ViewGroup)?.removeView(it) }
        actionRow = null

        val image = host.attachedImage()
        val imageModel = if (image == null) "" else AiClient.visionModel(p, Prefs.askVisionModel)
        val showThinking = Prefs.askShowThinking
        // 点下发送就先把思考区亮出来，否则推理模型前两秒静悄悄，用户以为没反应
        thinkExpanded = true
        thinkView?.tag = null
        thinkView?.visibility = if (showThinking) View.VISIBLE else View.GONE
        thinkView?.text = if (showThinking) host.string(R.string.ask_ai_thinking) else ""
        // 思考区已经在提示了，正文区就空着，别两处一起闪「正在…」
        bodyView?.text = if (showThinking) "" else host.string(R.string.ask_ai_connecting)

        val asked = q.take(500)
        // 历史 + 本轮提问一起发：长按选词提问、切换思考开关重发都吃同一份记忆
        val turns = AiMemory.snapshot() + AiTurn(
            "user", asked, image?.let { listOf(it) } ?: emptyList()
        )
        job = scope.launch {
            var lastUiAt = 0L
            var lastThink = ""
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    AiClient.streamChat(
                        p,
                        ASK_SYSTEM,
                        turns,
                        maxTokens = 500,
                        temperature = 0.6,
                        thinking = showThinking,
                        imageModel = imageModel
                    ) { think, content ->
                        // 思考全文每帧都留底，UI 才节流（150ms 一次，避免抖动）
                        lastThink = think
                        val now = SystemClock.uptimeMillis()
                        if (now - lastUiAt >= 150) {
                            lastUiAt = now
                            host.post { renderStream(think, content) }
                        }
                    }
                }
            }
            val answer = result.getOrNull()
            if (answer.isNullOrBlank()) {
                // 失败原因直接摆出来，别都报一句「语音失败」让人无从下手
                val msg = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: host.string(R.string.voice_failed)
                renderFinal(lastThink, msg)
                addActionRow(asked, null)
                return@launch
            }
            renderFinal(lastThink, answer)
            addActionRow(asked, answer)
            host.clearImage(silent = true)
            // 成功了才记账；失败重发不往历史里塞重复提问，开关重发同理
            if (!resend) {
                AiMemory.add("user", asked)
                AiMemory.add("assistant", answer)
            }
        }
    }

    /** 流式中间态：思考过程只留最后一段（推理动辄上千字），正文全量 */
    private fun renderStream(think: String, content: String) {
        if (think.isNotBlank()) {
            thinkView?.visibility = View.VISIBLE
            val tail = if (think.length > 700) "…" + think.takeLast(700) else think
            thinkView?.text = host.string(R.string.ask_ai_thinking_label) + "\n" + tail
        }
        if (content.isNotBlank()) {
            bodyView?.text = content
            follow(true)
        } else if (think.isNotBlank()) {
            // 还在思考：贴住思考区尾部，让滚动的推理文字始终在视野里
            follow(false)
        }
    }

    /** 收尾：正文定格；思考区折叠成一行，点击可展开全文 */
    private fun renderFinal(think: String, answer: String) {
        thinkExpanded = false
        if (think.isNotBlank()) {
            thinkView?.apply {
                tag = think.trim()
                visibility = View.VISIBLE
                text = host.string(R.string.ask_ai_thinking_done) + " · " +
                    host.string(R.string.ask_ai_thinking_expand)
            }
        } else {
            // 视觉模型（带图提问）往往不吐思考文本：发送时的「正在思考…」占位没人清，
            // 答完了还挂在屏幕上。没有思考内容就该把整块收掉。
            thinkView?.apply {
                tag = null
                text = ""
                visibility = View.GONE
            }
        }
        bodyView?.text = answer
        follow(true)
    }

    /** 思考区的展开 / 收起 */
    private fun toggleThink() {
        val v = thinkView ?: return
        val full = v.tag as? String
        if (full.isNullOrBlank()) return
        thinkExpanded = !thinkExpanded
        v.text = host.string(R.string.ask_ai_thinking_done) +
            if (thinkExpanded) {
                " · " + host.string(R.string.ask_ai_thinking_collapse) + "\n" + full
            } else {
                " · " + host.string(R.string.ask_ai_thinking_expand)
            }
        follow(thinkExpanded)
    }

    /**
     * 流式内容一直变长，不跟就会停在顶部看半截。
     * [stickToBottom] = true 贴整页底部（正文阶段），false 贴思考区尾部（思考阶段）。
     */
    private fun follow(stickToBottom: Boolean) {
        host.postScroll {
            val target = if (stickToBottom) {
                host.contentHeight()
            } else {
                val think = thinkView ?: return@postScroll
                think.top + think.height - host.scrollHeight() + host.dp(56)
            }
            host.scrollTo(target.coerceAtLeast(0))
        }
    }

    private fun addActionRow(asked: String, answer: String?) {
        val content = host.content() ?: return
        val row = LinearLayout(host.context()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, host.dp(10), 0, 0)
        }
        if (answer != null) {
            row.addView(host.button(host.string(R.string.ask_ai_insert)) {
                host.insertAnswer(asked, answer)
            })
        }
        row.addView(host.button(host.string(R.string.dialog_close)) { host.close() })
        content.addView(row)
        actionRow = row
    }

    /** 面板外（相册回图、清图）也会改图片状态，按钮跟着刷新 */
    fun refreshImageButton() {
        val has = host.attachedImage() != null
        imageButton?.apply {
            text = host.string(R.string.ask_ai_image) + if (has) " ✓" else " +"
            setTextColor(if (has) host.palette.accent else host.palette.onSurface)
        }
    }
}
