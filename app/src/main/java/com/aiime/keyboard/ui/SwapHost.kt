package com.aiime.keyboard.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout

/**
 * 两层叠放容器，用 **alpha** 切换「状态层」和「候选层」。
 *
 * ## 为什么要自己写这一层
 *
 * 候选栏原来靠 `visibility` 互换来和状态区（提示行 + 模型行）换位：
 * 显示时把候选栏高度设成那两行的实测高度、把两行设 GONE；收起时反过来。
 * 逻辑上净高度为 0，窗口高度不变，但**每一次切换都是一次完整的 requestLayout + measure + layout**：
 * GONE 的子 View 要从 LinearLayout 里被剔除、候选栏的 layoutParams.height 还要被重新赋值，
 * 于是整棵键盘树（按键那一百多个子 View）被重新量一遍。实测空闲↔组合切换 Janky frames 12.5%，
 * 快速连打时主线程根本追不上输入事件的节奏。
 *
 * 换成 alpha 之后：
 * - 两层都是 `match_parent` 永久在树上，**从不改 visibility、从不改 layoutParams、从不改高度**；
 * - `showLayer()` 只写两个 `alpha` 字段，`View.setAlpha` 不触发 requestLayout，
 *   alpha 为 0 的子树在硬件渲染层直接被跳过（不绘制），成本接近 0；
 * - 高度由第 0 层（状态层）的自然高度决定，键盘创建时量一次，之后整棵键盘树再也不重新量，
 *   所以输入法窗口高度在「空闲」和「打字」之间**恒定**（这是消除窗口 resize 掉帧的关键）。
 *
 * ## 触摸派发
 *
 * alpha = 0 的 View 依然会收到触摸事件（alpha 只影响绘制，不影响 hit test）。
 * 如果不管，点在候选区可能被 alpha=0 的状态层吃掉（反之亦然），表现为「点了没反应/点错东西」。
 * 所以重写 [dispatchTouchEvent]，**只把事件交给当前激活层**，另一层完全不参与。
 *
 * ## 无障碍
 *
 * alpha = 0 的子树对 TalkBack 依然是「可见」的，会被读出来。切层时同步改
 * `importantForAccessibility`，让读屏只走当前层。这个属性不影响布局，只通知无障碍服务刷新。
 */
class SwapHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    /** 0 = 状态层（提示行 + 模型行），1 = 候选层 */
    var activeIndex: Int = 0
        private set

    /**
     * 当前手势开始时所处的层。
     *
     * 点击候选会上屏，上屏后 [showLayer] 可能立刻切回状态层（比如候选空了）。
     * 如果 UP 事件那时被派发给新的一层，原来那个 chip 就收不到 UP，点击等于白点。
     * 所以 DOWN 时锁定层，整个手势（含 UP / CANCEL）都走同一层，结束后复位。
     */
    private var gestureLayer = -1

    /** 状态层量出来是 0 时的兜底高度：正常情况下状态层 = 提示行 24dp + 模型行 24dp = 48dp */
    private val fallbackHeightPx = (48 * resources.displayMetrics.density).toInt()

    /**
     * 层切换。只改 alpha，绝不碰 visibility / layoutParams / 高度。
     *
     * @param index 0 = 状态层，1 = 候选层；越界直接忽略，避免一次手误把整块键盘搞成两层全透明。
     */
    fun showLayer(index: Int) {
        if (index != 0 && index != 1) return
        // 不 early-return 相同 index：调用方可能刚重建过子 View，alpha 需要重新对齐一次。
        // 但有子 View 数量守卫，没装配完时直接返回。
        if (childCount < 2) {
            activeIndex = index
            return
        }
        activeIndex = index
        val stateLayer = getChildAt(0)
        val swapLayer = getChildAt(1)
        // setAlpha 走的是 RenderNode 的 alpha 属性，不 requestLayout，连 invalidate 都只在必要时发生。
        // 这就是本方案和 visibility 方案的本质差别：那一版每次都 requestLayout。
        if (stateLayer.alpha != (if (index == 0) 1f else 0f)) {
            stateLayer.alpha = if (index == 0) 1f else 0f
        }
        if (swapLayer.alpha != (if (index == 1) 1f else 0f)) {
            swapLayer.alpha = if (index == 1) 1f else 0f
        }
        // alpha = 0 在 TalkBack 眼里仍然是可见的，会读出不可见的按钮。
        // 同步关掉非激活层的整棵子树，读屏就不会串到另一层。
        applyLayerAccessibility(stateLayer, index == 0)
        applyLayerAccessibility(swapLayer, index == 1)
    }

    private fun applyLayerAccessibility(layer: View, important: Boolean) {
        val want = if (important) {
            IMPORTANT_FOR_ACCESSIBILITY_AUTO
        } else {
            IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        if (layer.importantForAccessibility != want) {
            layer.importantForAccessibility = want
        }
    }

    /**
     * 高度只由第 0 层（状态层）决定，候选层被强制成同样的高度。
     *
     * 这一条是「零 relayout」的地基：候选层内容再高（比如候选字号被系统字体放大到撑高），
     * 也不会反过来把 SwapHost 顶高、进而把输入法窗口撑大再缩回。
     * 状态层自己还是 wrap_content，提示行从 1 行长到 3 行时容器跟着长——那是罕见事件，允许。
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val stateLayer = getChildAt(0)
        val swapLayer = getChildAt(1)

        // 宽度两边都是精确值：整块区域宽度由 statusBar 决定，不需要再协商
        val childWidthSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)

        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val stateHeightSpec = if (heightMode == MeasureSpec.UNSPECIFIED) {
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        } else {
            // 上限跟着父容器给，避免提示行超长时把键盘顶出屏幕
            MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightMeasureSpec), MeasureSpec.AT_MOST)
        }
        stateLayer?.measure(childWidthSpec, stateHeightSpec)
        // 兜底：万一将来有代码把 hintRow / modelRow 置 GONE，状态层高度会变成 0，
        // 候选层就被 EXACTLY 约束成 0 → 候选栏 alpha=1 时高度为 0，用户看到空条且不报错。
        // 取 max(实测, 48dp) 保证这一块永远有正常高度。
        val measuredHeight = maxOf(stateLayer?.measuredHeight ?: 0, fallbackHeightPx)

        // 候选层拿精确高度：它内部是线性布局，内容不够就居中、多了就裁，绝不会撑高容器
        swapLayer?.measure(
            childWidthSpec,
            MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY)
        )

        val finalHeight = when (heightMode) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            else -> measuredHeight
        }
        setMeasuredDimension(width, finalHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        // 两层完全重叠：位置和尺寸都一样，切层时没有任何几何变化
        for (i in 0 until childCount) {
            getChildAt(i).layout(0, 0, w, h)
        }
    }

    /**
     * 只把事件交给当前激活层。
     *
     * 不走默认的「按绘制顺序倒序 hit test」，是因为 alpha = 0 的层依然能被命中：
     * 空闲态点状态行会被上面的候选层截胡，组合态点候选会被下面的状态层截胡。
     *
     * 一个手势内层号固定（见 [gestureLayer]），避免点击候选上屏、当帧就切层导致 UP 丢给另一层。
     *
     * DOWN 没被任何子 View 消费时（点在 16dp 编码行空白、行间留白）故意返回 true：
     * 返回 false 的话父容器（statusBar LinearLayout）会认为整块区域没人要，
     * 后续 MOVE / UP 就不再派给 SwapHost，「从空白处起手再拖到候选上」整段手势丢失。
     * 这里把整个手势收归本容器，成本只是一次布尔判断。
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (childCount < 2) {
            return super.dispatchTouchEvent(ev)
        }
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            gestureLayer = activeIndex
        }
        val index = when {
            action == MotionEvent.ACTION_DOWN -> activeIndex
            // 手势进行中：始终还给按下时那一层
            gestureLayer >= 0 -> gestureLayer
            else -> activeIndex
        }
        val target = getChildAt(index) ?: return super.dispatchTouchEvent(ev)
        // 两层坐标完全一致（都在 0,0 且同尺寸），事件不需要做坐标偏移
        val handled = target.dispatchTouchEvent(ev)
        if (action == MotionEvent.ACTION_DOWN && !handled) {
            // 点的是空白处：认领这个手势，但不改 gestureLayer（后续 MOVE/UP 仍走同一层判定）
            return true
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            gestureLayer = -1
        }
        return handled
    }
}
