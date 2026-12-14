package com.aiime.keyboard.ime

import android.content.Context
import android.graphics.BitmapFactory
import android.text.InputType
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.aiime.keyboard.Diag
import com.aiime.keyboard.R
import com.aiime.keyboard.ai.AiClient
import com.aiime.keyboard.ai.AiMemory
import com.aiime.keyboard.ai.AiTurn
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.theme.SkinDrawables
import com.aiime.keyboard.theme.SkinPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 「问 AI」面板：输入框、附图、思考区、回答区都长在键盘里，不弹对话框。
 *
 * 从 [AiImeService] 搬出来的原因：这一整块自带一棵视图树（插进 kbColumn、pane 是 WRAP_CONTENT，
 * 高度全靠自己限），又带着一条流式请求链路，和键盘绘制/候选栏没有共享逻辑。外面只关心两件事：
 * 现在光标是不是在面板里、面板是否还挂在当前输入视图上；其余（占位、折叠、贴底滚动）都在这里。
 */
class AskPanel(
    private val context: Context,
    private val host: Host,
    private val scope: CoroutineScope
) {

    interface Host {
        val palette: SkinPalette
        fun dp(v: Int): Int
        fun string(id: Int, vararg args: Any): String
        fun toast(text: String)
        /** 统一风格的胶囊按钮（与手写面板共用同一套样式） */
        fun button(label: String, accent: Boolean = false, onClick: () -> Unit): TextView
        fun buttonParams(weight: Float = 1f): LinearLayout.LayoutParams
        /** 小号说明文字 */
        fun text(text: String, color: Int, sizeSp: Float): TextView

        /** 面板开合：服务侧据此决定上屏/退格往哪儿走 */
        fun setAskMode(on: Boolean)
        /** 把光标判定切到面板输入框（带一个短暂的防抢回窗口） */
        fun markCursorFocus()
        fun commitText(text: String)
        fun clearComposition()
        fun refreshCandidates()
        fun postUi(block: () -> Unit)

        fun imageUrl(): String?
        fun clearImage(silent: Boolean = false)
        fun startImagePick()
        /** 让两个面板的图片按钮/预览同步一次 */
        fun renderImage()

        fun safeUnitsBefore(text: CharSequence?, fallback: Int): Int
    }

    private var pane: FrameLayout? = null
    private var ctxLine: TextView? = null
    private var question: EditText? = null
    private var previewRow: LinearLayout? = null
    private var previewImage: ImageView? = null
    private var imageButton: TextView? = null
    private var insertRow: LinearLayout? = null
    private var thinkBox: ScrollView? = null
    private var thinkText: TextView? = null
    private var answerBox: ScrollView? = null
    private var answerText: TextView? = null

    private var answer = ""
    private var busy = false
    private var thinkExpanded = false
    private var job: Job? = null

    val input: EditText? get() = question

    /** 面板是否还挂在当前输入视图上（换肤/换 App 会整块重建视图） */
    val isOnScreen: Boolean get() = pane?.visibility == View.VISIBLE

    fun setup(kbColumn: LinearLayout, keyboardPane: View) {
        val dp = host::dp
        val pal = host.palette
        val ctx = context

        val pane = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            visibility = View.GONE
            setBackgroundColor(pal.surface)
        }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }

        column.addView(
            host.text(host.string(R.string.ask_ai_dialog_hint), pal.muted, 11f).apply {
                setPadding(0, 0, 0, dp(6))
            }
        )

        // 记忆提示行：有上文时才出现，点了立刻开新对话
        val ctxLine = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(pal.accent)
            setPadding(0, 0, 0, dp(4))
            visibility = View.GONE
            setOnClickListener {
                AiMemory.clear()
                renderCtx()
                host.toast(host.string(R.string.ask_ai_ctx_cleared))
            }
        }
        column.addView(ctxLine)
        this.ctxLine = ctxLine

        // 真可编辑的输入框：点一下能放光标、能选中，键盘输入按光标位置插入
        val question = EditText(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(pal.onSurface)
            setHintTextColor(pal.muted)
            hint = host.string(R.string.ask_ai_hint)
            background = SkinDrawables.field(pal)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            minHeight = dp(40)
            maxLines = 3
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSingleLine = false
            isFocusable = true
            isFocusableInTouchMode = true
            setShowSoftInputOnFocus(false)
            setSelectAllOnFocus(false)
            // 用户点了这个框＝光标就在这儿：上屏/删除都改投面板
            setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) host.markCursorFocus()
                false // 返回 false，交给 EditText 自己处理点击/光标
            }
            // 真拿到焦点时再确认一次（是否触发取决于机型的输入法窗口焦点策略）
            setOnFocusChangeListener { _, has -> if (has) host.markCursorFocus() }
        }
        column.addView(question, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) })
        this.question = question

        // 附图预览：有图才出现，点一下就移除，避免用户不知道怎么撤销
        val previewRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(2), dp(6), dp(2), 0)
            setOnClickListener { host.clearImage() }
        }
        val thumb = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = SkinDrawables.key(pal)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }
        previewRow.addView(thumb)
        previewRow.addView(
            host.text(host.string(R.string.ask_ai_image_added), pal.muted, 11.5f)
                .apply { setPadding(dp(8), 0, 0, 0) }
        )
        column.addView(previewRow)
        this.previewRow = previewRow
        this.previewImage = thumb

        val buttons = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        buttons.addView(host.button(host.string(R.string.hw_clear)) {
            question.setText("")
            render()
        }, host.buttonParams(1f))
        buttons.addView(host.button(host.string(R.string.hw_close)) {
            close()
        }, host.buttonParams(1f))
        imageButton = host.button(host.string(R.string.ask_ai_image)) {
            host.startImagePick()
        }.also { buttons.addView(it, host.buttonParams(1f)) }
        // 四个按钮同权重：都是同级操作，主次靠颜色区分（发送用强调色），不靠宽度
        buttons.addView(host.button(host.string(R.string.ask_ai_send), accent = true) {
            send()
        }, host.buttonParams(1f))
        column.addView(buttons)

        // 思考过程：流式时在这里滚动灰色推理文字，答完折叠成一行
        val thinkBox = ScrollView(ctx).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(110)
            )
            isFillViewport = false
            setPadding(dp(2), dp(8), dp(2), 0)
            // 面板不是满高容器，靠限高兜住，不然几千字推理能把键盘挤出屏幕
            isVerticalScrollBarEnabled = true
        }
        val thinkText = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(pal.muted)
            setLineSpacing(dp(2).toFloat(), 1f)
            setOnClickListener { toggleThink() }
        }
        thinkBox.addView(thinkText, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        column.addView(thinkBox)
        this.thinkBox = thinkBox
        this.thinkText = thinkText

        // 回答区：固定上限 + 内部滚动。正文动辄几千字，裸 TextView 会随内容无限长，
        // 把整个键盘（pane 是 WRAP_CONTENT）顶出屏幕，超出部分没有滚动容器就完全滑不动。
        // 上限按可用键盘高度留一部分，短回答 WRAP_CONTENT 跟着内容走，不留空白。
        val answerBox = ScrollView(ctx).apply {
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
        val answerText = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(pal.onSurface)
            setPadding(dp(2), dp(8), dp(2), dp(2))
        }
        answerBox.addView(answerText, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        column.addView(answerBox)
        this.answerBox = answerBox
        this.answerText = answerText

        val insertRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        insertRow.addView(host.button(host.string(R.string.ask_ai_insert), accent = true) {
            val text = answer
            if (text.isNotBlank()) {
                close()
                host.commitText(text)
            }
        }, host.buttonParams(1f))
        column.addView(insertRow)
        this.insertRow = insertRow

        pane.addView(column)
        this.pane = pane

        val idx = kbColumn.indexOfChild(keyboardPane)
        kbColumn.addView(pane, if (idx >= 0) idx else kbColumn.childCount)

        refreshImageIndicator()
    }

    fun open(prefill: String = "") {
        val pane = pane ?: return
        host.setAskMode(true)
        question?.setText(prefill)
        answer = ""
        busy = false
        resetThink()
        refreshImageIndicator()
        render()
        renderCtx()
        question?.requestFocus()
        question?.setSelection(prefill.length)
        // 打开面板时光标就落在面板输入框里，上屏目标跟着切过来
        host.markCursorFocus()
        pane.visibility = View.VISIBLE
        // 键盘要留着：面板自己不能打字，用户还得用下面的键盘输入问题
        host.clearComposition()
        host.refreshCandidates()
    }

    fun close() {
        host.setAskMode(false)
        job?.cancel()
        job = null
        busy = false
        question?.setText("")
        answer = ""
        answerBox?.apply {
            layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            layoutParams = layoutParams
            scrollTo(0, 0)
            visibility = View.GONE
        }
        host.clearImage(silent = true)
        resetThink()
        pane?.visibility = View.GONE
        // 面板里可能留下了未上屏的组合串，收起时一并清掉
        host.clearComposition()
        host.refreshCandidates()
    }

    /** 记忆提示行：有上文就显示「已记住前 N 轮 · 点此新对话」，没有就隐藏。 */
    fun renderCtx() {
        val turns = AiMemory.userTurns()
        ctxLine?.apply {
            visibility = if (turns > 0) View.VISIBLE else View.GONE
            if (turns > 0) text = host.string(R.string.ask_ai_ctx_active, turns)
        }
    }

    /** 图片状态变了（选中/清除）时同步按钮与缩略图 */
    fun refreshImageIndicator() {
        val url = host.imageUrl()
        val has = url != null
        imageButton?.apply {
            text = host.string(R.string.ask_ai_image) + if (has) " ✓" else ""
            setTextColor(if (has) host.palette.accent else host.palette.onSurface)
        }
        previewRow?.visibility = if (has) View.VISIBLE else View.GONE
        if (has) {
            runCatching {
                val bytes = Base64.decode(url.orEmpty().substringAfter(",", ""), Base64.NO_WRAP)
                previewImage?.setImageBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            }
        } else {
            previewImage?.setImageBitmap(null)
        }
    }

    /** 清掉思考区，避免下次打开看到上一次的推理 */
    private fun resetThink() {
        thinkExpanded = false
        thinkText?.tag = null
        thinkText?.text = ""
        thinkBox?.visibility = View.GONE
        setThinkHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    fun render() {
        question?.hint = host.string(R.string.ask_ai_hint)
        val hasAnswer = answer.isNotBlank()
        // 思考区已经在显示「正在思考…」了，回答区就别再来一条同样的占位
        val thinkShowing = thinkBox?.visibility == View.VISIBLE
        val placeholder = busy && !hasAnswer && !thinkShowing
        val showAnswer = hasAnswer || placeholder
        answerBox?.visibility = if (showAnswer) View.VISIBLE else View.GONE
        answerText?.text = when {
            hasAnswer -> answer
            placeholder -> host.string(R.string.ask_ai_thinking)
            else -> ""
        }
        if (showAnswer) {
            fitAnswerHeight()
            if (hasAnswer) followBottom()
        }
        insertRow?.visibility = if (hasAnswer && !busy) View.VISIBLE else View.GONE
    }

    /**
     * 回答区高度跟内容自适应：短回答 WRAP_CONTENT 不留白，超过上限就限高并交给内部滚动。
     * 上限取屏幕高度的 1/4（钳在 150~280dp），任何机型都不会把键盘撑出屏幕。
     */
    private fun fitAnswerHeight() {
        val box = answerBox ?: return
        val tv = answerText ?: return
        box.post {
            if (answer.isBlank()) {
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
            val dm = context.resources.displayMetrics
            val screenDp = dm.heightPixels.toFloat() / dm.density
            val maxPx = host.dp((screenDp * 0.25f).toInt().coerceIn(150, 280))
            val need = tv.measuredHeight + box.paddingTop + box.paddingBottom
            val target = minOf(need, maxPx)
            if (box.layoutParams.height != target) {
                box.layoutParams.height = target
                box.layoutParams = box.layoutParams
            }
        }
    }

    /** 流式回答变长时贴底；用户已经手动上滑看历史就不抢滚动位置。 */
    private fun followBottom() {
        val box = answerBox ?: return
        box.post {
            val tv = answerText ?: return@post
            val atBottom = box.scrollY + box.height >= tv.height - host.dp(24)
            if (atBottom) box.fullScroll(View.FOCUS_DOWN)
        }
    }

    /** 往面板输入框的光标处插入文字（支持替换选中内容）。 */
    fun insert(text: String) {
        val edit = question ?: return
        val editable = edit.text ?: return
        val start = edit.selectionStart.coerceAtLeast(0)
        val end = edit.selectionEnd.coerceAtLeast(0)
        val from = minOf(start, end)
        val to = maxOf(start, end)
        editable.replace(from, to, text)
        edit.setSelection(from + text.length)
        render()
    }

    /** 退格：有选区删选区，否则删光标前一个字符。 */
    fun delete() {
        val edit = question ?: return
        val editable = edit.text ?: return
        val start = edit.selectionStart.coerceAtLeast(0)
        val end = edit.selectionEnd.coerceAtLeast(0)
        val from = minOf(start, end)
        val to = maxOf(start, end)
        if (from != to) {
            editable.delete(from, to)
            edit.setSelection(from)
        } else if (from > 0) {
            val n = host.safeUnitsBefore(editable.subSequence(0, from), 1)
            editable.delete(from - n, from)
            edit.setSelection(from - n)
        }
        render()
    }

    fun send() {
        if (busy) return
        val image = host.imageUrl()
        var q = question?.text?.toString()?.trim().orEmpty()
        if (q.isEmpty()) {
            // 只有图片也能问：贴图时文字不是必填
            if (image == null) {
                host.toast(host.string(R.string.hw_empty))
                return
            }
            q = host.string(R.string.ask_ai_image_prompt)
        }
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) {
            host.toast(host.string(R.string.voice_need_provider))
            return
        }
        // 有图就换视觉模型；同一个 Key 和 Base URL 不变
        val imageModel = if (image == null) "" else AiClient.visionModel(provider, Prefs.askVisionModel)
        busy = true
        answer = ""
        val showThinking = Prefs.askShowThinking
        // 点发送立刻把思考区亮出来，别让人盯着空面板等
        thinkExpanded = false
        thinkText?.tag = null
        thinkText?.text = if (showThinking) host.string(R.string.ask_ai_thinking) else ""
        thinkBox?.visibility = if (showThinking) View.VISIBLE else View.GONE
        setThinkHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
        render()

        job?.cancel()
        job = scope.launch {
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
                            host.postUi { renderStream(think, content) }
                        }
                    }
                }
            }
            busy = false
            val text = result.getOrNull()
            if (text.isNullOrBlank()) {
                val msg = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: host.string(R.string.voice_failed)
                renderFinal(lastThink, msg)
                host.toast(msg)
            } else {
                answer = text
                renderFinal(lastThink, text)
                // 成功了才记账：历史里不留失败重试的残句
                AiMemory.add("user", q)
                AiMemory.add("assistant", text)
                // 输入框让出来，用户接着打字追问；失败时才保留原问题方便重试
                question?.setText("")
                host.clearImage(silent = true)
                renderCtx()
            }
            render()
        }
    }

    /** 流式中间态：思考文字固定高度滚动跟随，正文实时进回答区 */
    private fun renderStream(think: String, content: String) {
        if (think.isNotBlank()) {
            thinkBox?.visibility = View.VISIBLE
            val tail = if (think.length > 700) "…" + think.takeLast(700) else think
            thinkText?.text = host.string(R.string.ask_ai_thinking_label) + "\n" + tail
            fitThinkHeight()
            thinkBox?.let { box -> box.post { box.fullScroll(View.FOCUS_DOWN) } }
        }
        if (content.isNotBlank()) answer = content
        render()
    }

    /** 收尾：思考区折叠成一行，答案定格 */
    private fun renderFinal(think: String, text: String) {
        if (think.isNotBlank()) {
            thinkExpanded = false
            thinkText?.apply {
                tag = think.trim()
                this.text = host.string(R.string.ask_ai_thinking_done) + " · " +
                    host.string(R.string.ask_ai_thinking_expand)
            }
            thinkBox?.visibility = View.VISIBLE
            setThinkHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
        } else {
            // 带图提问走视觉模型，通常没有思考文本；发送时的「正在思考…」占位必须收掉
            thinkExpanded = false
            thinkText?.apply {
                tag = null
                this.text = ""
            }
            thinkBox?.visibility = View.GONE
        }
        answer = text
    }

    private fun setThinkHeight(px: Int) {
        thinkBox?.layoutParams?.let { lp ->
            if (lp.height != px) {
                lp.height = px
                thinkBox?.layoutParams = lp
            }
        }
    }

    /**
     * 思考区高度按内容自适应，只有超过 [maxPx] 才收住并允许滚动。
     * 固定高度会让短思考下面拖一片空白，正是「展开后中间空一大块」的原因。
     */
    private fun fitThinkHeight(maxPx: Int = host.dp(110)) {
        val box = thinkBox ?: return
        val tv = thinkText ?: return
        box.post {
            val w = box.width - box.paddingLeft - box.paddingRight
            if (w <= 0) return@post
            tv.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val need = tv.measuredHeight + box.paddingTop + box.paddingBottom
            setThinkHeight(if (need > maxPx) maxPx else need)
        }
    }

    private fun toggleThink() {
        val v = thinkText ?: return
        val full = v.tag as? String
        if (full.isNullOrBlank()) return
        thinkExpanded = !thinkExpanded
        if (thinkExpanded) {
            fitThinkHeight()
        } else {
            setThinkHeight(ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        v.text = host.string(R.string.ask_ai_thinking_done) +
            if (thinkExpanded) {
                " · " + host.string(R.string.ask_ai_thinking_collapse) + "\n" + full
            } else {
                " · " + host.string(R.string.ask_ai_thinking_expand)
            }
    }
}
