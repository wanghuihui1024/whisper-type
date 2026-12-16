package com.aiime.keyboard.ui

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import kotlin.math.abs

/**
 * 候选行容器：在候选栏上左右滑动翻页。
 *
 * 候选条本身可以横向滚动（长句候选放不下时），两个手势会打架，所以按「意图」分流：
 *
 * - **快滑**（> 700px/s）或者已经滚到尽头：翻页；
 * - **慢拖**：交给里层的 [HorizontalScrollView] 继续滚，不动页码。
 *
 * 这样「一划就翻页」和「长候选拖着看」都还在，用户不用先分清自己在哪个模式里。
 * 拦截只在横向位移超过 touchSlop 且明显横向时才发生，纵向滑动和点击都不受影响。
 */
class PageSwipeRow(context: Context) : LinearLayout(context) {

    /** 翻页回调：true = 下一页（手指往左），false = 上一页 */
    var onPage: ((forward: Boolean) -> Unit)? = null

    /** 里层的候选横滚，用来判断「还能不能继续滚」 */
    var scrollHost: HorizontalScrollView? = null

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val threshold = (40 * resources.displayMetrics.density).toInt()

    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var lastX = 0f
    /** 这一轮手势已经判过方向了，别每帧重判 */
    private var decided = false
    private var paging = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                downAt = System.currentTimeMillis()
                decided = false
                paging = false
            }

            MotionEvent.ACTION_MOVE -> {
                if (decided) return paging
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (abs(dy) > slop && abs(dy) > abs(dx)) {
                    // 竖向动作：不是翻页，交回给子 View
                    decided = true
                    paging = false
                    return false
                }
                if (abs(dx) <= slop || abs(dx) < abs(dy) * 1.5f) return false
                decided = true
                val forward = dx < 0
                val speed = abs(dx) / (System.currentTimeMillis() - downAt).coerceAtLeast(1) * 1000
                // 滚到头（或压根没得滚）时，再慢的拖也该翻页
                val atEdge = scrollHost?.canScrollHorizontally(if (forward) 1 else -1) != true
                paging = speed > 700 || atEdge
                if (paging) {
                    lastX = ev.x
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                decided = false
                paging = false
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                lastX = ev.x
                return true
            }

            MotionEvent.ACTION_UP -> {
                val dx = ev.x - downX
                val turn = abs(dx) >= threshold
                val forward = dx < 0
                paging = false
                decided = false
                if (turn) {
                    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    onPage?.invoke(forward)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                paging = false
                decided = false
                return true
            }

            else -> return paging
        }
    }
}
