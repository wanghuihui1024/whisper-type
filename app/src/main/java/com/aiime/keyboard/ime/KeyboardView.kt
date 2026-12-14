package com.aiime.keyboard.ime

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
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
    }

    companion object {
        /** 按下时键位缩到多小：足够明显，又不至于让键面上的字跟着糊掉 */
        private const val PRESS_SCALE = 0.94f

        /**
         * 魅族 Flyme 会在导航栏区域铺一层近黑的对比度底衬，键盘底行两角的
         * 「123/符」「完成」正好压在底衬边上，视觉上像两块黑灰方块。
         * 只在 Flyme 上把这两格的键帽画透明——点击/长按逻辑完全不动，
         * 回车和数字符号入口照旧可用，只是看不见。
         */
        private val hideCornerKeys: Boolean by lazy {
            val tag = "${android.os.Build.MANUFACTURER} ${android.os.Build.BRAND}".lowercase()
            tag.contains("meizu") || tag.contains("flyme")
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    /** 删除键：连续删除的脉冲动画要直接改它的键帽 */
    private var deleteKey: TextView? = null

    /** 左下角那一格：在 ⇧ 和「;」之间切换，也是大小写状态的唯一可视化 */
    private var semiSlot: TextView? = null

    /** 最近一次画出来的删除键；键盘重建后引用会换新的 */
    fun deleteKeyView(): TextView? = deleteKey

    /** 整块键盘重绘；键帽引用一并失效，交给本次装配重新填 */
    fun render(b: ViewKeyboardBinding, rows: List<RowSpec>, rowHeightPx: Int) {
        b.keyboardPane.removeAllViews()
        deleteKey = null
        semiSlot = null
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
            // 字母页底行的两个角键（123/符、完成）在 Flyme 上画透明。
            // 用「这一行里有 123/符」来认底行，九键和全键盘都命中，
            // 又不会误伤表情页/符号页同样带 Enter 的那一行。
            val isLetterBottomRow = hideCornerKeys && spec.keys.any { it.label == "123/符" }
            spec.keys.forEach { key ->
                if (key.action is KeyAction.Spacer) {
                    row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, key.weight))
                } else {
                    val invisibleCorner = isLetterBottomRow &&
                        (key.action is KeyAction.ToSymbols || key.action is KeyAction.Enter)
                    row.addView(buildKey(key, invisibleCorner))
                }
            }
            b.keyboardPane.addView(row)
        }
        updateSemiSlot()
    }

    private fun buildKey(spec: KeySpec, invisibleCorner: Boolean = false): TextView {
        val ctx = host.context()
        // 中英切换键要在一格里同时画「中 英 + 连线 + 当前高亮」，用自定义绘制
        val key: TextView = if (spec.action is KeyAction.ToggleChinese) {
            LangKeyView(ctx).apply {
                chinese = host.chinese()
                palette = host.palette
            }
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
            background = if (invisibleCorner) {
                // 键盘窗口本身透明，魅族助理(LauncherAssistantOverlayWindow)会在底行两角
                // 画魔法棒/扫描图标。这两格要用底板色实心盖住，不能真透明——
                // 否则图标会透过键帽冒出来，看着像两个没收掉的按钮。
                val base = host.palette.surface
                android.graphics.drawable.ColorDrawable(
                    Color.rgb(Color.red(base), Color.green(base), Color.blue(base))
                )
            } else {
                when {
                    spec.accent -> SkinDrawables.keyAccentInset(host.palette)
                    // 中英键要跟同一行其它键一个形状：中文态只是底色变浅强调色，
                    // 圆角不再按胶囊画，否则整排键里就它一个是椭圆
                    spec.action is KeyAction.ToggleChinese ->
                        if (spec.highlight) SkinDrawables.keySoftInset(host.palette)
                        else SkinDrawables.keyInset(host.palette)
                    spec.highlight -> SkinDrawables.pillAccentInset(host.palette)
                    else -> SkinDrawables.keyInset(host.palette)
                }
            }
            setTextColor(
                if (invisibleCorner) Color.TRANSPARENT
                else when {
                    spec.accent -> host.palette.onAccent
                    spec.highlight -> host.palette.accent
                    else -> host.palette.onSurface
                }
            )
        }
        if (spec.action is KeyAction.Shift) semiSlot = key
        if (spec.action is KeyAction.Delete) deleteKey = key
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
     * 空格键拖拽移动光标。
     * 按下不消费事件（保留正常点击出空格），滑过阈值后接管并阻止这次上屏。
     */
    private fun setupSpaceCursorDrag(key: TextView) {
        val threshold = host.dp(6).toFloat()
        var downX = 0f
        var lastX = 0f
        var dragging = false

        key.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    lastX = event.rawX
                    dragging = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) {
                        if (Math.abs(event.rawX - downX) < threshold) return@setOnTouchListener false
                        dragging = true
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
