package com.aiime.keyboard.ime

import android.content.Context
import android.os.Handler
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.aiime.keyboard.R
import com.aiime.keyboard.databinding.ViewKeyboardBinding
import com.aiime.keyboard.rime.RimeEngine
import com.aiime.keyboard.ui.CjkFont

/**
 * 候选网格：把整块键盘区域铺满候选，一屏看全这一页（最多 30 个）。
 *
 * 顶行那一条横向滚动的空间太小，字多一点就得滑半天；网格按 6 列排，
 * 顺序和顶行完全一致（都过 [Host.order]），避免同一编码下两处第一不一样。
 *
 * 翻页刻意先铺加载动画、下一帧再去调 JNI：词库大时翻页会卡住当前帧，
 * 直接点下去就调的话，用户看到的是「按钮按了没反应」。
 */
class CandidateGrid(private val host: Host, private val handler: Handler) {

    interface Host {
        fun context(): Context
        fun binding(): ViewKeyboardBinding?
        fun dp(v: Int): Int
        fun string(id: Int): String
        fun color(id: Int): Int
        fun muted(): Int
        fun onSurface(): Int
        fun openPanel(title: String)
        fun closePanel()
        fun text(text: String, color: Int, sizeSp: Float): TextView
        fun button(label: String, onClick: () -> Unit): TextView
        fun tapFeedback(v: View)
        fun order(list: List<RimeEngine.Candidate>, code: String): List<RimeEngine.Candidate>
        fun commit(text: String)
        fun refreshCandidates()
        fun rememberPick(code: String, word: String)
    }

    fun show() = build()

    /**
     * 翻页并重建网格：先把加载动画铺上、让这一帧渲染出去，再调 JNI 翻页。
     */
    fun turnPage(prev: Boolean) {
        val b = host.binding() ?: return
        b.panelContent.removeAllViews()
        b.panelContent.addView(loadingRow())
        handler.postDelayed({
            if (prev) RimeEngine.pagePrev() else RimeEngine.pageNext()
            build()
        }, 60)
    }

    private fun build() {
        val b = host.binding() ?: return
        val comp = RimeEngine.composition() ?: return
        val pickCode = RimeEngine.rawInput()
        val list = host.order(comp.candidates, pickCode)
        if (list.isEmpty()) return

        val ctx = host.context()
        host.openPanel("${comp.preedit} · 第 ${comp.pageNumber + 1} 页 · ${list.size} 个")
        val cols = 6
        list.chunked(cols).forEach { items ->
            val rowView = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            items.forEach { cand ->
                // cand.pageIndex 是页内原始下标，空槽已被过滤，网格自然左对齐
                rowView.addView(gridCell(cand.text, cand.pageIndex, pickCode))
            }
            // 末行补空位，保持每列等宽对齐
            while (rowView.childCount < cols) {
                rowView.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            }
            b.panelContent.addView(rowView)
        }

        // 翻页：上一页 / 下一页都按实际页情况给，翻完重新铺一遍网格
        if (comp.pageNumber > 0 || !comp.isLastPage) {
            val nav = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, host.dp(8), 0, 0)
            }
            if (comp.pageNumber > 0) {
                nav.addView(host.button(host.string(R.string.cand_prev_page)) { turnPage(prev = true) })
            }
            if (!comp.isLastPage) {
                nav.addView(host.button(host.string(R.string.cand_next_page)) { turnPage(prev = false) })
            }
            b.panelContent.addView(nav)
        }
    }

    /** 候选网格里的加载动画 */
    private fun loadingRow(): LinearLayout {
        val ctx = host.context()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, host.dp(28), 0, 0)
        }
        row.addView(android.widget.ProgressBar(ctx, null, android.R.attr.progressBarStyleSmall).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(host.color(R.color.accent))
            layoutParams = LinearLayout.LayoutParams(host.dp(16), host.dp(16))
                .apply { marginEnd = host.dp(8) }
        })
        row.addView(host.text(host.string(R.string.cand_loading), host.muted(), 12f))
        return row
    }

    /** 网格里的一个候选格 */
    private fun gridCell(text: String, index: Int, code: String = ""): TextView =
        TextView(host.context()).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            CjkFont.get(host.context())?.let { typeface = it }
            setTextColor(host.onSurface())
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setBackgroundResource(R.drawable.bg_key)
            setPadding(host.dp(2), host.dp(9), host.dp(2), host.dp(9))
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(host.dp(2), host.dp(2), host.dp(2), host.dp(2)) }
            setOnClickListener { v ->
                host.tapFeedback(v)
                // 面板显示期间输入法失焦，先关再上屏
                host.closePanel()
                handler.postDelayed({
                    host.rememberPick(code, text)
                    RimeEngine.selectOnPage(index)
                    RimeEngine.takeCommit()?.let { host.commit(it) }
                    host.refreshCandidates()
                }, 300)
            }
        }
}
