package com.aiime.keyboard.ime

import android.content.Context
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import com.aiime.keyboard.databinding.ViewKeyboardBinding
import com.aiime.keyboard.theme.SkinDrawables
import com.aiime.keyboard.theme.SkinPalette
import com.aiime.keyboard.ui.LangKeyView

/**
 * 键面绘制与键位触摸：把 [RowSpec] 列表铺成一行行键帽，并给每个键绑上
 * 「按下即出字」「长按 ⌫ 清空」「长按 ⇧ 锁大写」「空格拖光标」这些手感细节。
 *
 * 从 [AiImeService] 搬出来的原因：这一块只跟「键帽长什么样、手指怎么碰」有关，
 * 出字之后干什么（上屏、翻页、切方案）全在服务里。改键位手感不用再碰输入逻辑。
 *
 * 布局数据（哪些键、什么标签）仍由服务算好传进来，这里不读 Page / 布局配置。
 */
internal class KeyboardView(private val host: Host) {

    interface Host {
        fun context(): Context
        fun dp(v: Int): Int
        val palette: SkinPalette
        fun chinese(): Boolean

        /** 当前页要画的键位行 */
        fun rows(): List<RowSpec>

        /** 每一行的高度（px），九宫格比全键盘矮 */
        fun rowHeightPx(): Int
        fun tapFeedback(v: View)

        /** 键位动作：上屏字符、删字、换页、切中英…都由服务处理 */
        fun onKey(action: KeyAction)
        fun clearAllText()
        fun moveCursor(steps: Int)
        fun refreshCandidates()
        fun showSchemaPanel()

        /** 长按 ⇧：直接锁大写 */
        fun lockShift()
        fun shift(): Boolean
        fun shiftLock(): Boolean

        /** 组合态下左下角那格显示分号而不是 ⇧ */
        fun semiSlotActive(): Boolean

        /** 空格长按说话是否开启（设置里可关掉，回到纯拖光标） */
        fun spaceTalkEnabled(): Boolean
        /** 按下空格开始录音；返回 false 表示没开录（权限/账号没配好），照常出空格 */
        fun startVoiceHold(): Boolean
        /** 松开空格结束录音 */
        fun endVoiceHold()

        /**
         * 当前是不是符号页。符号页整页可横向滑动换分类，
         * 所以这一页的键要改成「抬起才出字」，滑动过程才不会被当成打字。
         */
        fun symbolSwipeEnabled(): Boolean
        /** 符号页横滑换分类：+1 下一个、-1 上一个 */
        fun swipeSymbolGroup(delta: Int)
        /**
         * 这个方向还能不能再翻一页。表情页是最末一页，继续往后滑没有下一屏，
         * 得先在滑动之前问一句，不然内容会白滑出去一趟又原样滑回来。
         */
        fun canSwipeSymbol(delta: Int): Boolean
    }

    companion object {
        /** 按下时键位缩到多小：足够明显，又不至于让键面上的字跟着糊掉 */
        private const val PRESS_SCALE = 0.94f

        /**
         * 需要做光学居中的全角标点：这些字形在一个 em 方框里都蹲在左下角（基线对齐）。
         * 「？！」不在此列 —— 它们的墨迹本来就在方框中间，再推就偏上了。
         */
        private val BASELINE_PUNCT = setOf("，", "。", "、", "；", "：")

        /**
         * 上面这些标点的墨迹中心相对 em 方框中心的偏移（单位 em）。
         * 魅族 20 Pro 20sp（68px）实测：「，」墨迹中心比字宽中心左 16px、低 10.5px，
         * 折成 em 就是 0.235 / 0.155。
         */
        private const val PUNCT_DX_EM = 0.235f
        private const val PUNCT_DY_EM = -0.155f

        /**
         * 横滑跟手比例：严格 1:1 —— 手指按住屏幕挪了多少像素，键区就挪多少像素。
         * 之前是 0.95，手指走 300px 键区只走 285px，看着"追不上手"。
         */
        private const val DRAG_RATIO = 1f
        /**
         * 跟手最多能拉到键区宽度的多少。
         * 原来是 0.38，手指还在继续走、画面已经顶住不动，那一段最像"卡";放到 1 屏以后
         * 手指走多远画面就跟多远，剩下的交给松手后的换页动画。
         */
        private const val DRAG_LIMIT = 1f
        /** 位移不到这个比例就当没滑，直接回弹，避免轻轻一蹭就翻页 */
        private const val SWAP_MIN = 0.07f
        /** 换类时旧内容退出、新内容进入的横向位移（相对键区宽度） */
        private const val SWAP_OFFSET = 0.44f
        /** 退出 / 进入的时长，加起来接近主流输入法一次翻页的观感 */
        private const val SWAP_OUT_MS = 80L
        private const val SWAP_IN_MS = 210L
        /** 点分类图标切页时的淡出 / 淡入 */
        private const val FADE_OUT_MS = 55L
        private const val FADE_IN_MS = 130L
    }

    /**
     * 全角标点键面：把墨迹（而不是字宽方框）摆到键面正中。
     *
     * TextView 的 GRAVITY_CENTER 是按 em 方框居中的，可「，」「。」的墨迹只占方框左下角
     * 一小块，于是中文态下看着又偏左又偏下（用户反馈「逗号句号靠左」）。
     * 这里只平移 onDraw 的画布：布局、可点区域、键帽背景一律不动。
     */
    private class OpticalKeyView(ctx: Context) : TextView(ctx) {
        var inkShiftX = 0f
        var inkShiftY = 0f

        override fun onDraw(canvas: Canvas) {
            canvas.save()
            canvas.translate(inkShiftX, inkShiftY)
            super.onDraw(canvas)
            canvas.restore()
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    /** 删除键：连续删除的脉冲动画要直接改它的键帽 */
    private var deleteKey: TextView? = null

    /** 左下角那一格：在 ⇧ 和「;」之间切换，也是大小写状态的唯一可视化 */
    private var semiSlot: TextView? = null

    /**
     * 键区容器（字符网格 + 分类栏都在里面）。
     * 符号页横滑换分类时整块跟着手指走，换页时也是它在滑动，所以要在装配时抓住引用。
     */
    private var pane: LinearLayout? = null

    /**
     * 可以跟着横滑走的行：只有键位行。
     * 底部那排分类图标要钉在原地不动，所以把它单独拎出来，永远不参与位移和淡出。
     */
    private var keyRows = ArrayList<View>()

    /** 底部分类栏本身；点分类切页时跟键位一起淡一下，但绝不位移 */
    private var tabRow: View? = null

    /** 最近一次画出来的删除键；键盘重建后引用会换新的 */
    fun deleteKeyView(): TextView? = deleteKey

    /** 整块键盘重绘；键帽引用一并失效，交给本次装配重新填 */
    fun render(b: ViewKeyboardBinding, rows: List<RowSpec>, rowHeightPx: Int) {
        pane = b.keyboardPane
        b.keyboardPane.removeAllViews()
        deleteKey = null
        semiSlot = null
        keyRows = ArrayList()
        tabRow = null
        val ctx = b.keyboardPane.context
        rows.forEach { spec ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    rowHeightPx
                )
                setPadding(host.dp(spec.paddingDp), 0, host.dp(spec.paddingDp), 0)
            }
            spec.keys.forEach { key ->
                if (key.action is KeyAction.Spacer) {
                    row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, key.weight))
                } else {
                    row.addView(buildKey(key))
                }
            }
            b.keyboardPane.addView(row)
            // 分类栏钉住不动，其它行才跟着横滑走
            if (spec.keys.any { it.action is KeyAction.SymbolTab }) tabRow = row
            else keyRows.add(row)
        }
        updateSemiSlot()
        // 空白格 / 行间空隙也能横滑换类（最近使用页没几个符号时全靠它）
        bindBlankSwipe()
    }

    private fun buildKey(spec: KeySpec): TextView {
        val ctx = host.context()
        // 中英切换键要在一格里同时画「中 英 + 连线 + 当前高亮」，用自定义绘制
        val key: TextView = if (spec.action is KeyAction.ToggleChinese) {
            LangKeyView(ctx).apply {
                chinese = host.chinese()
                palette = host.palette
            }
        } else if (spec.label in BASELINE_PUNCT) {
            // 全角标点要按墨迹居中，光按字宽居中会偏左偏下
            OpticalKeyView(ctx)
        } else {
            TextView(ctx)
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
                spec.accent -> SkinDrawables.keyAccentInset(host.palette)
                // 中英键要跟同一行其它键一个形状：中文态只是底色变浅强调色，
                // 圆角不再按胶囊画，否则整排键里就它一个是椭圆
                spec.action is KeyAction.ToggleChinese ->
                    if (spec.highlight) SkinDrawables.keySoftInset(host.palette)
                    else SkinDrawables.keyInset(host.palette)
                spec.highlight -> SkinDrawables.pillAccentInset(host.palette)
                else -> SkinDrawables.keyInset(host.palette)
            }
            setTextColor(
                when {
                    spec.accent -> host.palette.onAccent
                    spec.highlight -> host.palette.accent
                    else -> host.palette.onSurface
                }
            )
        }
        if (spec.action is KeyAction.Shift) semiSlot = key
        if (spec.action is KeyAction.Delete) deleteKey = key
        // 按键面字号折算位移，九键的 18sp 标点才会跟着缩小，不会推过头
        if (key is OpticalKeyView) {
            val em = key.paint.textSize
            key.inkShiftX = PUNCT_DX_EM * em
            key.inkShiftY = PUNCT_DY_EM * em
        }
        // 无障碍点击（TalkBack）走这条；手指触摸在 ACTION_DOWN 里就已经出字，不会落到这里
        key.setOnClickListener {
            host.tapFeedback(it)
            host.onKey(tapActionOf(spec))
        }
        when (spec.action) {
            // 空格要保留点按出空格 + 长按拖光标，中英键长按是切方案，都不能按下即触发
            is KeyAction.Space -> setupSpaceCursorDrag(key)
            is KeyAction.ToggleChinese -> key.setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                host.showSchemaPanel()
                true
            }
            // 符号页的字符键、分类键、以及「用过的符号会出现在这里」这类说明键：
            // 整页横滑换分类，所以改成「抬起才出字」；表情页同理，滑出去还得能滑回来
            is KeyAction.Text, is KeyAction.SymbolTab, is KeyAction.Noop, is KeyAction.EmojiPick ->
                if (host.symbolSwipeEnabled()) bindSwipeToType(key, spec)
                else bindPressToType(key, spec)
            else -> bindPressToType(key, spec)
        }
        return key
    }

    /**
     * 符号页专用：手指横向划过整页就换分类，原地抬起才出字。
     *
     * 别的页都是 DOWN 即出字，这里不能那么干 —— 符号页要从哪一格起手都行，
     * 按下就上屏的话，一滑过去先落一个「，」再换页，等于每滑一次都误打一个字。
     * 代价是符号页的出字时机挪到抬起，比字母页慢一点点；符号本来就是一下一下点的，
     * 换来「整页可滑」这笔账是划算的。
     *
     * 跟手：起手死区只有一个 touchSlop（以前是两倍，手指得先走 50 多像素画面才动，
     * 那一段就是"手指走了画面没走"的来源），出了死区就 1:1 贴着手指走。
     * 横向不明显大于纵向时不动，免得手指上下蹭一下键区跟着左右乱飘。
     */
    private fun bindSwipeToType(key: TextView, spec: KeySpec) {
        val slop = ViewConfiguration.get(host.context()).scaledTouchSlop.toFloat()
        var downX = 0f
        var downY = 0f
        var swiping = false

        key.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    swiping = false
                    // 上一次换页的滑动动画可能还没收尾，先把键区按回原位再接手
                    settlePane()
                    v.isPressed = true
                    v.scaleX = PRESS_SCALE
                    v.scaleY = PRESS_SCALE
                    host.tapFeedback(v)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val adx = Math.abs(dx)
                    val ady = Math.abs(e.rawY - downY)
                    if (!swiping && adx > slop && adx > ady * 1.25f) {
                        swiping = true
                        // 滑开了就别再把键帽压在按下态，免得看着像已经按下去了
                        v.isPressed = false
                        v.animate().scaleX(1f).scaleY(1f)
                            .setDuration(70)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                    }
                    // 出了死区就贴着手指走：纵向更明显时不动，交给系统滚动
                    if (adx > slop && adx > ady) dragPane(dx)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(90)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                    if (swiping) {
                        // 往左滑 = 往后翻（内容跟着手指走），往右滑回上一类
                        val w = pane?.width ?: 0
                        val moved = keyRows.firstOrNull()?.translationX ?: 0f
                        if (w > 0 && Math.abs(moved) < w * SWAP_MIN) {
                            // 只是手抖蹭了一下，回弹就好，不翻页
                            settlePane()
                        } else {
                            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            settleSwipe(if (e.rawX < downX) 1 else -1)
                        }
                    } else {
                        settlePane()
                        val action = tapActionOf(spec)
                        // 点分类图标没有明确方向，用一次轻微淡入淡出代替硬跳
                        if (action is KeyAction.SymbolTab) crossFade { host.onKey(action) }
                        else host.onKey(action)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    v.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                    settlePane()
                    true
                }
                else -> true
            }
        }
    }

    /**
     * 空白处的横滑：最近使用页没几个符号时，格子里全是占位 View，
     * 手指落在这些空位上原来什么都不会发生，滑到旁边的分类就滑不动。
     * 这里把整块键区容器也当手势区，只处理「滑」，点空白仍然什么都不做。
     *
     * 键帽自己会先吃掉 DOWN，所以这套逻辑只在没按到键的地方生效，两者不会打架。
     */
    private fun bindBlankSwipe() {
        val p = pane ?: return
        val slop = ViewConfiguration.get(host.context()).scaledTouchSlop.toFloat()
        var downX = 0f
        var downY = 0f
        var swiping = false
        p.setOnTouchListener { _, e ->
            // 只有符号页支持横滑换类，别的页别抢手势
            if (!host.symbolSwipeEnabled()) return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    swiping = false
                    settlePane()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val adx = Math.abs(dx)
                    val ady = Math.abs(e.rawY - downY)
                    if (!swiping && adx > slop && adx > ady * 1.25f) swiping = true
                    // 和键帽上的那套一样：出了死区就 1:1 跟手
                    if (adx > slop && adx > ady) dragPane(dx)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (swiping) {
                        val w = pane?.width ?: 0
                        val moved = keyRows.firstOrNull()?.translationX ?: 0f
                        if (w > 0 && Math.abs(moved) < w * SWAP_MIN) {
                            settlePane()
                        } else {
                            settleSwipe(if (e.rawX < downX) 1 else -1)
                        }
                    } else {
                        // 点在空白处：不翻页，也不留位移
                        settlePane()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    settlePane()
                    true
                }
                else -> true
            }
        }
    }

    /**
     * 跟手位移：只挪键位行，底部分类栏永远待在原地。
     *
     * 严格 1:1 平移，只做很轻的压暗（最多 15%）。以前到大半屏就压到 0.75 那么淡，
     * 加上位移被 limit 卡住，看着像内容没跟上手指。
     */
    private fun dragPane(dx: Float) {
        val w = pane?.width ?: 0
        if (w <= 0) return
        val limit = w * DRAG_LIMIT
        val t = (dx * DRAG_RATIO).coerceIn(-limit, limit)
        val a = 1f - 0.15f * (Math.abs(t) / w).coerceAtMost(1f)
        keyRows.forEach {
            it.animate().cancel()
            it.translationX = t
            it.alpha = a
        }
    }

    /** 把若干行一起挪到目标位置；结束回调只挂在最后一行上，避免重复触发 */
    private fun animateRows(
        toX: Float,
        toAlpha: Float,
        duration: Long,
        onEnd: (() -> Unit)? = null
    ) {
        val rows = keyRows
        if (rows.isEmpty()) {
            onEnd?.invoke()
            return
        }
        rows.forEachIndexed { i, row ->
            row.animate().cancel()
            val a = row.animate()
                .translationX(toX)
                .alpha(toAlpha)
                .setDuration(duration)
                .setInterpolator(DecelerateInterpolator())
            if (i == rows.size - 1 && onEnd != null) a.withEndAction(onEnd)
            a.start()
        }
    }

    /**
     * 松手换类：键位行顺着手指方向滑出并淡出，新的一屏从反方向滑进来。
     * 分类栏不动，所以视线里是「键面翻页、图标常驻」。
     *
     * 已经翻到头（表情页再往后）就只回弹：滑出去一趟却发现没有下一屏，
     * 内容原样滑回来，看着像"卡在同一页反复滑"，不如干脆不滑。
     */
    private fun settleSwipe(delta: Int) {
        if (!host.canSwipeSymbol(delta)) {
            settlePane()
            return
        }
        val w = pane?.width ?: 0
        if (pane == null || w <= 0) {
            host.swipeSymbolGroup(delta)
            return
        }
        // 从手指停下的位置接着往外送，不往回缩：
        // 手指已经拖到 0.8 屏，松手后又蹦回 0.44 屏再滑出去，那一下最显得不跟手
        val current = keyRows.firstOrNull()?.translationX ?: 0f
        val exit = if (delta > 0) -1f else 1f
        val span = Math.max(Math.abs(current), w * SWAP_OFFSET).coerceAtMost(w.toFloat())
        val outX = exit * span
        animateRows(outX, 0.25f, SWAP_OUT_MS) {
            host.swipeSymbolGroup(delta)
            // render() 已经换了一批行，新的一屏先摆到反侧再滑回来
            keyRows.forEach {
                it.animate().cancel()
                it.translationX = -outX
                it.alpha = 0.25f
            }
            animateRows(0f, 1f, SWAP_IN_MS)
        }
    }

    /**
     * 点分类图标切页：没有方向可循，就轻轻淡出再淡入，比硬切柔和；位置全程不动。
     *
     * 底部分类栏不参与任何动画：新的一排一画出来就是实心，看着只是高亮挪了个位。
     * 早先这里让它跟着淡一下，结果每点一次图标底下都暗一下再亮，像整排闪了下电。
     */
    private fun crossFade(run: () -> Unit) {
        if (pane == null || (pane?.width ?: 0) <= 0) {
            run()
            return
        }
        val fadeTo = 0.2f
        animateRows(0f, fadeTo, FADE_OUT_MS) {
            run()
            keyRows.forEach {
                it.animate().cancel()
                it.translationX = 0f
                it.alpha = fadeTo
            }
            animateRows(0f, 1f, FADE_IN_MS)
            tabRow?.let { row ->
                row.animate().cancel()
                row.alpha = 1f
            }
        }
    }

    /** 把键位行滑回原位（点按抬起、手势取消、以及上一次动画没走完时都要复位） */
    private fun settlePane() {
        val rows = keyRows
        val needReset = rows.any { it.translationX != 0f || it.alpha != 1f } ||
            rows.isEmpty()
        if (!needReset) return
        animateRows(0f, 1f, 80)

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
                    host.clearAllText()
                }
            }
            is KeyAction.Shift -> Runnable {
                // 组合态下这格是分号，长按不该把大写锁打开
                if (held && !host.semiSlotActive()) {
                    key.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    host.lockShift()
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
                    host.tapFeedback(v)
                    host.onKey(tapActionOf(spec))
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
        if (spec.action is KeyAction.Shift && host.semiSlotActive()) {
            KeyAction.Text(";")
        } else {
            spec.action
        }

    /**
     * 空格键：点一下出空格，按住说话，滑动拖光标。
     *
     * 三个动作挤在一个键上，优先级按「按住时长 → 位移」判：
     * 按下先挂着，260ms 还没滑动就当按住说话；一旦滑过 6dp 立刻转成拖光标，
     * 并取消说话计时——打字时顺手带一下空格不会被误录。
     */
    private fun setupSpaceCursorDrag(key: TextView) {
        val threshold = host.dp(6).toFloat()
        var downX = 0f
        var lastX = 0f
        var dragging = false
        var talking = false

        val startTalk = Runnable {
            if (!dragging && host.spaceTalkEnabled() && host.startVoiceHold()) {
                talking = true
                key.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        }

        key.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    lastX = event.rawX
                    dragging = false
                    talking = false
                    handler.postDelayed(startTalk, 260)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (talking) return@setOnTouchListener true
                    if (!dragging) {
                        if (Math.abs(event.rawX - downX) < threshold) return@setOnTouchListener false
                        dragging = true
                        handler.removeCallbacks(startTalk)
                        key.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    }
                    val delta = event.rawX - lastX
                    val steps = (delta / host.dp(9)).toInt()
                    if (steps != 0) {
                        host.moveCursor(steps)
                        lastX += steps * host.dp(9)
                    }
                    true
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(startTalk)
                    if (talking) {
                        talking = false
                        key.isPressed = false
                        host.endVoiceHold()
                        // 吃掉这次抬起：不然松手还会再补一个空格
                        return@setOnTouchListener true
                    }
                    val wasDragging = dragging
                    dragging = false
                    // 拖动过就不让这次触摸落到 onClick，避免多出一个空格
                    wasDragging
                }
                else -> false
            }
        }
    }

    /** 组合态开始/结束时，只把左下角那格在 ⇧ 和 ; 之间换掉。 */
    fun updateSemiSlot() {
        val key = semiSlot ?: return
        if (host.semiSlotActive()) {
            key.text = ";"
            key.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            // 这格此刻是分号，不该再带着大小写的底色
            key.background = SkinDrawables.keyInset(host.palette)
            key.setTextColor(host.palette.onSurface)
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
    fun applyShiftVisual() {
        val key = semiSlot ?: return
        key.background = when {
            host.shiftLock() -> SkinDrawables.keyAccentInset(host.palette)
            host.shift() -> SkinDrawables.pillAccentInset(host.palette)
            else -> SkinDrawables.keyInset(host.palette)
        }
        key.setTextColor(
            when {
                host.shiftLock() -> host.palette.onAccent
                host.shift() -> host.palette.accent
                else -> host.palette.onSurface
            }
        )
    }
}
