package com.aiime.keyboard.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.HorizontalScrollView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 只用来翻整页的横向容器：跟手拖动，松手后按方向翻一页并对齐。
 *
 * 没用 ViewPager2 是为了不多引一个依赖；也不用 HorizontalScrollView 自带的惯性，
 * 因为它一甩能冲过好几页，再弹回来很难看。这里自己算位移，一次手势最多一页。
 */
class SnapPager @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : HorizontalScrollView(context, attrs) {

    /** 页码变化（含手指拖动过程中的实时变化） */
    var onPageSelected: ((Int) -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var baseScroll = 0
    private var basePage = 0
    private var dragging = false

    private val pageWidth: Int
        get() {
            val track = getChildAt(0) as? android.view.ViewGroup ?: return 0
            if (track.childCount == 0) return 0
            return track.getChildAt(0).width
        }

    private val pageCount: Int
        get() = (getChildAt(0) as? android.view.ViewGroup)?.childCount ?: 0

    private val maxScroll: Int
        get() = (pageWidth * pageCount - width).coerceAtLeast(0)

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                baseScroll = scrollX
                basePage = currentPage()
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(ev.x - downX)
                val dy = abs(ev.y - downY)
                // 横向意图明确才接管，否则把点击留给页面里的按钮
                if (!dragging && dx > touchSlop && dx > dy) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                baseScroll = scrollX
                basePage = currentPage()
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) {
                    val dx = abs(ev.x - downX)
                    val dy = abs(ev.y - downY)
                    if (dx > touchSlop && dx > dy) dragging = true else return true
                }
                val offset = baseScroll + (downX - ev.x).roundToInt()
                scrollTo(offset.coerceIn(0, maxScroll), 0)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val dx = downX - ev.x
                // 用按下那一刻的页做基准：拖动过程中 scrollX 已经动了，拿它算会多翻一页
                val current = basePage
                // 拖过 1/6 页就翻一页；没拖够就退回原来那页
                val target = if (ev.actionMasked == MotionEvent.ACTION_CANCEL ||
                    abs(dx) <= pageWidth / 6f
                ) {
                    current
                } else {
                    current + if (dx > 0) 1 else -1
                }.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
                settleTo(target)
                dragging = false
                return true
            }
        }
        return true
    }

    private fun currentPage(): Int {
        val w = pageWidth
        if (w <= 0) return 0
        return (scrollX.toFloat() / w).roundToInt().coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    }

    /** 外部直接翻到某一页（目前只有初始化时对齐用） */
    fun settleTo(page: Int) {
        val w = pageWidth
        if (w <= 0) return
        onPageSelected?.invoke(page)
        smoothScrollTo(page * w, 0)
    }

    override fun fling(velocityX: Int) {
        // 关掉惯性：翻页靠松手时的方向判断，不需要甩多远就滚多远
    }
}
