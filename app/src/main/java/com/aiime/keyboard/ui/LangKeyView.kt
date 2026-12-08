package com.aiime.keyboard.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.widget.TextView
import com.aiime.keyboard.theme.SkinPalette

/**
 * 中英切换键：左边「中」、右边「英」，中间两条连线表示两者互切。
 * 当前所处的输入状态用强调色 + 加粗放大表示，另一个字降级成灰色小字。
 *
 * 用自定义 onDraw 而不是直接塞文本，是因为这个键要在一格里同时表达
 * 「两个状态 + 当前是哪个」，纯文字做不到。
 */
class LangKeyView(context: Context) : TextView(context) {

    /** 当前是否中文输入状态 */
    var chinese: Boolean = true

    /** 取色表，随皮肤/明暗模式变化，每次重建键盘时由外部注入 */
    var palette: SkinPalette? = null

    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        val p = palette
        if (p == null) {
            super.onDraw(canvas)
            return
        }
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cy = h / 2f

        // 整组内容限宽居中：九宫格里键很宽，不能让「中」「英」被甩到两头
        val groupW = minOf(w - dp(4f), dp(46f))
        if (groupW <= dp(12f)) return
        val left = (w - groupW) / 2f
        val cellW = groupW * 0.30f
        val cxLeft = left + cellW / 2f
        val cxRight = left + groupW - cellW / 2f

        val activeSize = dp(14.5f)
        val idleSize = dp(10f)

        drawGlyph(canvas, "中", cxLeft, cy, chinese, activeSize, idleSize, p.accent, p.muted)
        drawGlyph(canvas, "英", cxRight, cy, !chinese, activeSize, idleSize, p.accent, p.muted)

        // 两条带箭头的短线（上→右、下→左），表达「互相切换」。
        // 画成等长的两条平线会和汉字「二」撞脸，所以必须带箭头。
        linePaint.color = p.muted
        linePaint.alpha = 150
        linePaint.strokeWidth = dp(1.1f)
        val x1 = left + cellW + dp(3.0f)
        val x2 = left + groupW - cellW - dp(3.0f)
        if (x2 - x1 > dp(6f)) {
            val dy = dp(2.8f)
            val head = dp(1.7f)
            // 上：向右
            canvas.drawLine(x1, cy - dy, x2, cy - dy, linePaint)
            canvas.drawLine(x2, cy - dy, x2 - head, cy - dy - head * 0.8f, linePaint)
            canvas.drawLine(x2, cy - dy, x2 - head, cy - dy + head * 0.8f, linePaint)
            // 下：向左
            canvas.drawLine(x1, cy + dy, x2, cy + dy, linePaint)
            canvas.drawLine(x1, cy + dy, x1 + head, cy + dy - head * 0.8f, linePaint)
            canvas.drawLine(x1, cy + dy, x1 + head, cy + dy + head * 0.8f, linePaint)
        }
    }

    private fun drawGlyph(
        canvas: Canvas,
        text: String,
        cx: Float,
        cy: Float,
        active: Boolean,
        activeSize: Float,
        idleSize: Float,
        activeColor: Int,
        idleColor: Int
    ) {
        glyphPaint.textSize = if (active) activeSize else idleSize
        glyphPaint.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        glyphPaint.color = if (active) activeColor else idleColor
        glyphPaint.alpha = if (active) 255 else 175
        val fm = glyphPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, cx, baseline, glyphPaint)
    }
}
