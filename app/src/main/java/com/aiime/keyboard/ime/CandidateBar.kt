package com.aiime.keyboard.ime

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.aiime.keyboard.Perf
import com.aiime.keyboard.R
import com.aiime.keyboard.data.CandidateMemory
import com.aiime.keyboard.data.PhraseStore
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.databinding.ViewKeyboardBinding
import com.aiime.keyboard.rime.PinyinGuess
import com.aiime.keyboard.rime.RimeEngine
import com.aiime.keyboard.theme.SkinPalette
import com.aiime.keyboard.ui.SwapHost
import com.aiime.keyboard.ui.ChipKind
import com.aiime.keyboard.ui.ChipPool
import com.aiime.keyboard.ui.ChipSpec
import com.aiime.keyboard.ui.PageSwipeRow

/**
 * 候选栏：编码行 + 候选横滚行 + 翻页/展开按钮，以及它和状态区（提示行 + 模型行）的叠层互换。
 *
 * 从 [AiImeService] 搬出来的原因：这一块只有「画候选」和「决定露哪一层」两件事，
 * 读引擎快照、写 chip、切 alpha 都在内部完成；上屏行为（选中候选之后干什么）仍在服务里，
 * 由 [ChipPool] 的回调接走。
 */
class CandidateBar(
    private val host: Host,
    private val chips: ChipPool
) {

    interface Host {
        val palette: SkinPalette
        fun context(): Context
        fun dp(v: Int): Int
        fun string(id: Int, vararg args: Any): String
        fun color(id: Int): Int
        fun tapFeedback(v: View)
        /** 把文字提交到宿主输入框（语音纠错、短语上屏都走它） */
        fun commit(text: String)
        fun keyboardVisible(): Boolean
        fun chinese(): Boolean
        /** 当前键盘布局，见 [Prefs.LAYOUT_QWERTY] */
        fun layoutId(): String
        /** 词库部署期间攒下的按键，编码行要显示它们 */
        fun pendingKeysText(): String
        /** 词库部署完成，把攒下的键补上屏 */
        fun flushPendingKeys()
        /** 长按删除键后的提示是否正占用编码行 */
        fun clearHintPending(): Boolean
        /** 录音 / 识别中的临时提示，非空时占用编码行 */
        fun voiceStatus(): String?
        /** 语音纠错建议的修正文本 */
        fun voiceFix(): String?
        /** 语音成稿备选：说完一句给几条改写版 */
        fun voiceAlts(): List<String>
        fun applyVoiceAlt(text: String)
        fun applyVoiceFix(fix: String)
        fun dropVoiceFix()
        /** 上屏后的联想词 */
        fun predictList(): List<String>
        fun clearPredict()
        /** AI 边打边补全的续写文本，null 表示没有 */
        fun smartSuggestion(): String?
        /** 续写请求正在路上（还没结果） */
        fun smartPending(): Boolean
        /** 上一次请求没拿回内容（限流/断网），候选行要明说「通道忙」 */
        fun smartBusy(): Boolean
        /** 点了续写格：补全并清掉 */
        fun applySmartCompose()
        /** 展开候选网格（铺满键盘区） */
        fun showGrid()
        /** 组合开始/结束时左下角 ⇧ 与 ; 的切换，见 AiImeService.updateSemiSlot */
        fun syncSemiSlot(composing: Boolean)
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

    /** 候选栏是否正占着「提示行 + 模型行」的位置（见 [applySwap]） */
    var swapActive = false
        private set

    private val rowHeightDp = 32

    fun setup(b: ViewKeyboardBinding) {
        // 换肤 / 系统切深浅色都会整块重建输入视图，候选 chip 池必须先清空，
        // 否则池里的 TextView 还挂在上一棵树的 candidateRow 上（详见 resetChipPool）。
        chips.reset()
        // 候选栏 = 两行：上行是用户敲出来的编码，下行是对应的候选 + 翻页/展开。
        //
        // 为什么是两行：用户要一眼看清「我敲的是什么码、对应哪些候选」，挤成一行时
        // 编码和候选互相抢宽度，长编码直接把候选挤没了。
        // 但整块高度被状态区钉死（提示行 ≈24dp + 模型行 24dp = 48dp）——
        // 高度一旦随内容变，输入法窗口就会 resize，那是掉帧的主要来源。
        // 所以两行只能压进 48dp：编码 16dp + 候选 32dp，候选字号相应缩到 15sp。
        val bar = LinearLayout(host.context()).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            // 上下不要 padding：16 + 32 = 48 正好等于容器高度，多 1dp 就会把候选行裁掉
            setPadding(host.dp(12), 0, host.dp(6), 0)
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
        val preeditRow = LinearLayout(host.context()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                host.dp(16)
            )
        }
        preeditView = TextView(host.context()).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(host.palette.muted)
            maxLines = 1
            // 编码从左边开始敲，超长截断时保留右端（最新那个键）
            ellipsize = TextUtils.TruncateAt.START
            // 不加 maxWidth：这一行是整条独占的（342dp），宽松到能放下 28 个 12sp 汉字宽度。
            // 旧单行布局留的 maxWidth=120dp 会让 `nihaoshijie` 只显示成「…o sang chan che」，
            // 长按删除提示「提示：长按删除键可一次清空输入框」也会被砍掉最关键的前半句。
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(host.dp(2), 0, host.dp(4), 0)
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
        // 候选行外面这层负责「左右滑动翻页」，见 PageSwipeRow：
        // 快滑或滚到尽头就翻页，慢拖仍然交给候选条自己滚。
        val candidateRowHost = PageSwipeRow(host.context()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                host.dp(rowHeightDp)
            )
            onPage = { forward ->
                val moved = if (forward) RimeEngine.pageNext() else RimeEngine.pagePrev()
                if (moved) refresh(pageTurn = true, forward = forward)
            }
        }
        candidateRow = LinearLayout(host.context()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                host.dp(rowHeightDp)
            )
        }
        // 候选按内容宽度排，放不下就横向滚动。
        // 等分几份会把整句候选裁成两个字，看着是「今天」，点下去上屏一整句。
        val scroll = android.widget.HorizontalScrollView(host.context()).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                0,
                host.dp(rowHeightDp),
                1f
            )
        }
        scroll.addView(candidateRow)
        candidateScroll = scroll
        candidateRowHost.scrollHost = scroll
        candidateRowHost.addView(scroll)
        val rowWrap = LinearLayout(host.context()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                host.dp(rowHeightDp)
            )
        }
        // 撤销不再挂在候选栏：上屏后没有候选时它会独占一行，
        // 让候选区看起来「留了一行空白」，改到编辑工具面板里
        prevPageBtn = pageButton("‹") {
            if (RimeEngine.pagePrev()) refresh(pageTurn = true, forward = false)
        }
        nextPageBtn = pageButton("›") {
            if (RimeEngine.pageNext()) refresh(pageTurn = true, forward = true)
        }
        rowWrap.addView(prevPageBtn)
        rowWrap.addView(nextPageBtn)
        // 候选多的时候给一个「展开」，把键盘区域铺成候选网格
        val gridBtn = pageButton("⌄") { host.showGrid() }.apply { visibility = View.GONE }
        rowWrap.addView(gridBtn)
        gridBtnRef = gridBtn
        pageRow = rowWrap
        candidateRowHost.addView(rowWrap)
        bar.addView(candidateRowHost)
        candidateBar = bar
        // 先把候选格建好：第一次组合的那一帧不再现场 new TextView，见 prewarmChips 注释
        candidateRow?.let { chips.prewarm(it, 10) }

        // ── 装配 SwapHost：状态层（第 0 层）+ 候选层（第 1 层） ─────────
        // 把 hintRow / modelRow 从 statusBar 里摘出来，装进一个纵向容器当状态层。
        // 摘的是 View 对象本身、id 没变、树也还是同一棵（statusBar 的后代），
        // 所以 ViewBinding 的 b.hintRow / b.modelRow 引用继续有效，不用改任何调用点。
        val stateLayer = LinearLayout(host.context()).apply {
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

        val hostView = SwapHost(host.context()).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        // 第 0 层：状态层，wrap_content —— 它的自然高度就是 SwapHost 的高度
        hostView.addView(
            stateLayer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        // 第 1 层：候选栏，match_parent —— 高度被 onMeasure 强制成第 0 层的高度
        hostView.addView(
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
            hostView,
            insertAt,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        swapHost = hostView
        // 新建的视图里状态区是可见的，标记跟着复位，否则下一次 applySwap 会以为已经换过了。
        // 顺手把两层 alpha 对齐一次：状态层 1、候选层 0。
        swapActive = false
        hostView.showLayer(0)
    }

    fun refresh(pageTurn: Boolean = false, forward: Boolean = true) {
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
        host.syncSemiSlot(composing)

        if (!host.keyboardVisible() || !host.chinese()) {
            applySwap(false)
            return
        }
        if (!RimeEngine.isReady) {
            // 词库部署期间候选区不能空着：空着用户只会以为键盘坏了。
            // 有攒下的键就显示编码，没有就明说在部署/失败，给出重试入口。
            val preparing = RimeEngine.state == RimeEngine.State.PREPARING
            updatePageButtons(0, true, hasCandidates = false)
            preedit.text = when {
                host.pendingKeysText().isNotEmpty() -> host.pendingKeysText()
                preparing -> host.string(R.string.rime_preparing)
                else -> host.string(R.string.rime_failed)
            }
            preedit.visibility = View.VISIBLE
            chips.clear(row)
            if (!preparing) {
                row.addView(voiceFixChip(host.string(R.string.rime_retry), true) {
                    RimeEngine.prepareAsync(host.context()) { ok ->
                        if (ok) host.flushPendingKeys()
                        refresh()
                    }
                    refresh()
                })
            }
            layout(preedit, row)
            return
        }

        // 长按删除提示：短暂占用编码行，优先级最高
        if (host.clearHintPending()) {
            updatePageButtons(0, true, hasCandidates = false)
            preedit.text = host.string(R.string.hint_long_press_delete)
            preedit.visibility = View.VISIBLE
            chips.clear(row)
            layout(preedit, row)
            return
        }

        // 录音 / 识别中：编码行让给语音状态提示。
        // 但「⚠ 失败提示」不能挡住打字：用户看到失败后大概率立刻改打字，
        // 此时只要已经有组合串/待上屏键/联想，就优先显示真实候选。
        val vs = host.voiceStatus()
        val failureHint = vs != null && vs.startsWith("⚠")
        val userTyping = composing || host.pendingKeysText().isNotEmpty() || host.predictList().isNotEmpty()
        if (vs != null && !(failureHint && userTyping)) {
            updatePageButtons(0, true, hasCandidates = false)
            preedit.text = vs
            preedit.visibility = View.VISIBLE
            chips.clear(row)
            layout(preedit, row)
            return
        }

        // 语音成稿备选：说完一句准备发出去的话，几条改写版并排，点一条整段替换
        val alts = host.voiceAlts()
        if (alts.isNotEmpty() && comp?.preedit.isNullOrEmpty()) {
            applySwap(true)
            updatePageButtons(0, true, hasCandidates = false)
            preedit.text = host.string(R.string.voice_alts_hint)
            preedit.visibility = View.VISIBLE
            chips.clear(row)
            alts.forEach { alt ->
                row.addView(
                    voiceFixChip(
                        if (alt.length > 12) alt.take(12) + "…" else alt,
                        true
                    ) { host.applyVoiceAlt(alt) }
                )
            }
            row.addView(
                voiceFixChip(host.string(R.string.voice_fix_keep), false) {
                    host.dropVoiceFix()
                    refresh()
                }
            )
            return
        }

        // AI 纠错建议：不自动改写，把修正版和「保留原文」并排放，用户点一下才生效
        val fix = host.voiceFix()
        if (fix != null && comp?.preedit.isNullOrEmpty()) {
            applySwap(true)
            updatePageButtons(0, true, hasCandidates = false)
            preedit.text = host.string(R.string.voice_fix_hint)
            preedit.visibility = View.VISIBLE
            chips.clear(row)
            row.addView(
                voiceFixChip(
                    fix.take(14) + if (fix.length > 14) "…" else "",
                    true
                ) { host.applyVoiceFix(fix) }
            )
            row.addView(
                voiceFixChip(host.string(R.string.voice_fix_keep), false) {
                    host.dropVoiceFix()
                    refresh()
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
            // 长按删过的词不再出现；按文本过滤，不按下标，不会影响 pageIndex 回选
            val schema = RimeEngine.currentSchema()
            val list = orderCandidates(raw, pickCode)
                .filterNot { CandidateMemory.isBlocked(schema, pickCode, it.text) }
            Perf.mark("ui.order", tOrder)
            updatePageButtons(comp.pageNumber, comp.isLastPage, list.isNotEmpty())
            if (list.isEmpty()) {
                // 非法拼音（比如连打错键）也要把组合串显示出来，否则用户以为键盘没反应
                preedit.text = if (host.layoutId() == Prefs.LAYOUT_QWERTY) comp.preedit else ""
                preedit.visibility = View.VISIBLE
                chips.clear(row)
                layout(preedit, row)
                return
            }
            // 九宫格输入的是数字码，显示 6464 对用户没意义；
            // 用候选反推拼音（数字码吻合才显示），推不出来也要显示原始数字码，
            // 绝不留空——否则用户敲了一串键，编码行却是空的，以为输入丢了。
            val code = if (host.layoutId() != Prefs.LAYOUT_QWERTY) {
                // 首个候选往往是单词/组句，拼音未必覆盖整串数字码，反推会失败；
                // 挨个试本页候选（都用 Rime 原始候选，不用重排后的），取第一个能
                // 完整吻合的；全都推不出来就退回数字码，保证编码行始终有东西。
                val guessed = raw.firstNotNullOfOrNull { PinyinGuess.guess(host.context(), it.text, comp.preedit) }
                guessed ?: comp.preedit.replace(" ", "")
            } else {
                comp.preedit
            }
            if (preedit.text.toString() != code) preedit.text = code
            preedit.visibility = View.VISIBLE
            // 自定义短语优先占位：命中编码就排在最前面，一点即上屏
            val specs = ArrayList<ChipSpec>(12)
            // AI 续写排最前：它是「这句话接下来写什么」，点一下补上，比选词更省一步。
            // 还没回来时先挂一个淡占位——否则用户无从判断「打太快没触发」还是「在等模型」。
            val smart = host.smartSuggestion()
            when {
                smart != null -> specs.add(ChipSpec(smart, -1, ChipKind.SMART))
                host.smartBusy() -> specs.add(ChipSpec("通道忙", -1, ChipKind.SMART_PENDING))
                host.smartPending() -> specs.add(ChipSpec("…", -1, ChipKind.SMART_PENDING))
            }
            PhraseStore.match(comp.preedit).forEach { p ->
                specs.add(ChipSpec(p.text, -1, ChipKind.PHRASE))
            }
            // 顶行只放前 8 个：每页已放大到 30，全塞进来就变成一条无尽长条
            val head = list.take(8)
            head.forEach { item ->
                // 用 pageIndex 而不是循环序号：候选已被过滤掉空槽，序号会对不上
                specs.add(ChipSpec(item.text, item.pageIndex, ChipKind.CANDIDATE, pickCode))
            }
            chips.bind(row, specs)
            // 还有更多候选时露出「展开」，点开是铺满键盘的网格
            gridBtnRef?.visibility = if (list.size > head.size) View.VISIBLE else View.GONE
            candidateScroll?.visibility = View.VISIBLE
            if (pageTurn) {
                // 新一页从头看，再按翻页方向给一点位移，避免硬切
                candidateScroll?.scrollTo(0, 0)
                animatePageTurn(row, forward)
            }
            layout(preedit, row)
        } else if (host.predictList().isNotEmpty()) {
            updatePageButtons(0, true, false)
            // 上屏后：显示下文联想
            preedit.visibility = View.GONE
            chips.bind(row, host.predictList().mapIndexed { index, word ->
                ChipSpec(word, index, ChipKind.PREDICT)
            })
            layout(preedit, row)
        } else {
            updatePageButtons(0, true, false)
            // 没有候选、没有联想就没东西可显示：整条收起，
            // 不能只隐藏候选文字，否则会留下空白行
            preedit.visibility = View.GONE
            chips.bind(row, emptyList())
            layout(preedit, row)
        }
    }

    /** 只把编码行切出来显示一行文案（语音状态、长按删除提示），不重建候选 */
    fun showStatusLine(text: String) {
        candidateBar ?: return
        val preedit = preeditView ?: return
        if (!host.keyboardVisible()) return
        applySwap(true)
        preedit.visibility = View.VISIBLE
        preedit.text = text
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
    fun applySwap(showBar: Boolean) {
        val hostView = swapHost ?: return
        // 不改 visibility、不改高度、不改 layoutParams——只切 alpha。
        // 同值重复调用也照常走一遍，成本是两个 float 比较，比判断状态更省心。
        hostView.showLayer(if (showBar) 1 else 0)
        swapActive = showBar
    }

    /**
     * 统一决定候选栏的占位。
     *
     * 有编码/候选/联想时才显示，且通过 [applySwap] 顶掉状态区，
     * 保证输入法窗口高度在「空闲」和「打字」之间不变。
     */
    private fun layout(preedit: TextView, row: LinearLayout) {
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
        applySwap(host.keyboardVisible() && host.chinese() && (hasPreedit || hasCandidates || hasButtons))
        Perf.mark("ui.layout", tLayout)
    }

    /**
     * 翻页过渡：淡入 + 沿翻页方向小位移 + 轻微放大。
     * 时长压到 150ms，跟手不拖沓；用减速曲线收尾更自然。
     */
    private fun animatePageTurn(row: LinearLayout, forward: Boolean) {
        row.animate().cancel()
        row.alpha = 0f
        row.translationX = host.dp(if (forward) 12 else -12).toFloat()
        row.scaleX = 0.97f
        row.animate()
            .alpha(1f)
            .translationX(0f)
            .scaleX(1f)
            .setDuration(150)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
    }

    /** 只有真的有上一页/下一页才显示箭头，避免按了没反应。 */
    private fun updatePageButtons(page: Int, isLastPage: Boolean, hasCandidates: Boolean) {
        prevPageBtn?.visibility = if (hasCandidates && page > 0) View.VISIBLE else View.GONE
        nextPageBtn?.visibility = if (hasCandidates && !isLastPage) View.VISIBLE else View.GONE
        // 光标键已挪到编辑工具面板：候选栏这一行要留给候选本身
    }

    /** 纠错候选专用 chip：主选项用强调色，保留原文用次要色 */
    private fun voiceFixChip(label: String, accent: Boolean, onClick: () -> Unit): TextView =
        TextView(host.context()).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(host.color(if (accent) R.color.accent else R.color.muted))
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(host.dp(12), 0, host.dp(12), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply { minimumWidth = host.dp(56) }
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun pageButton(label: String, onClick: () -> Unit): TextView = TextView(host.context()).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(host.palette.muted)
        gravity = Gravity.CENTER
        setPadding(host.dp(6), 0, host.dp(6), 0)
        layoutParams = LinearLayout.LayoutParams(host.dp(28), ViewGroup.LayoutParams.MATCH_PARENT)
        isClickable = true
        setOnClickListener {
            host.tapFeedback(it)
            onClick()
        }
    }

    /** 视图是否已经建好（换肤重建期间会短暂为 false） */
    fun isReady(): Boolean = candidateBar != null

    /** 诊断用：候选栏当前的可见性 / 高度 / 层状态 */
    fun debugState(): String {
        val bar = candidateBar
        return "swapActive=$swapActive hostH=${swapHost?.height} " +
            "rowKids=${candidateRow?.childCount} pageRowVis=${pageRow?.visibility} " +
            "preeditVis=${preeditView?.visibility} preedit='${preeditView?.text}' " +
            "scrollVis=${candidateScroll?.visibility} barH=${bar?.height}"
    }

    /** 诊断用：叠层的上下位置与实测高度 */
    fun debugGeometry(): String =
        "swapTop=${swapHost?.top} swapH=${swapHost?.height} " +
            "stateH=${swapHost?.getChildAt(0)?.height} " +
            "barH=${swapHost?.getChildAt(1)?.height}"

    companion object {
        /**
         * 把「同一编码下用户选过的词」提到候选最前面。
         *
         * 只在当前页内重排，candidate.pageIndex 原样保留：上屏还是按 Rime 的原始下标选，
         * 顺序变了也不会点错字。
         */
        fun orderCandidates(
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
        fun rememberPick(code: String, word: String) {
            if (code.isBlank() || word.isBlank()) return
            CandidateMemory.remember(RimeEngine.currentSchema(), code, word)
        }
    }
}

