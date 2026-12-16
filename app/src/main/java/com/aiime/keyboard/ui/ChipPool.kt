package com.aiime.keyboard.ui

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.aiime.keyboard.Perf
import com.aiime.keyboard.theme.SkinDrawables
import com.aiime.keyboard.theme.SkinPalette

/** 一个候选格的内容。点击行为完全由它决定，视图只负责显示，这样同一批 View 可以在不同按键之间反复用。 */
data class ChipSpec(
    val text: String,
    val index: Int,
    val kind: Int,
    val code: String = ""
)

/** 候选格类型：普通拼音候选 / 上屏后的联想 / 自定义短语 / AI 续写 */
object ChipKind {
    const val CANDIDATE = 0
    const val PREDICT = 1
    const val PHRASE = 2

    /** AI 边打边补全：点一下把续写补上，显示时前缀「✨」但上屏不带 */
    const val SMART = 3

    /** 续写正在路上：只放一个淡的「✨ …」占位，让用户知道已经问了，别再干等 */
    const val SMART_PENDING = 4
}

/**
 * 候选 chip 的复用池与样式。
 *
 * 从 [com.aiime.keyboard.ime.AiImeService] 里搬出来：它只关心「一个 LinearLayout 里摆若干候选格、
 * 尽量不新建 View」，点下去之后是上屏还是选词，由 [onSpecClick] 交回输入法决定。
 *
 * 池子里 View 的三种状态要分清：
 * - 文字变 → 只改 text；
 * - 类型变（候选/短语） → 重新走 [styleChip]，字号颜色背景都不同；
 * - 这次用不到 → GONE，不销毁，下次直接复用。
 */
class ChipPool(
    private val context: Context,
    private val palette: () -> SkinPalette,
    private val dp: (Int) -> Int,
    private val onSpecClick: (ChipSpec, View) -> Unit,
    /** 长按候选：目前只有「不再推荐」这一个动作，返回 true 表示已处理 */
    private val onSpecLongClick: ((ChipSpec, View) -> Boolean)? = null
) {

    private val views = ArrayList<TextView>()

    /**
     * 清池。
     *
     * 池子跨「输入视图重建」存活；而重建时（换肤、系统切深浅色）候选行是一棵全新的 LinearLayout，
     * 池里的 TextView 却还挂在旧行上，parent 不是 null。于是 [bind] 的「不属于本行就挂回去」
     * 会先把它从旧 parent 摘下来——能挂上，但文字色是建池那一刻按旧皮肤取的，
     * 深色下仍是浅色模式的深色字，落在深色底上照样看不见。
     * 所以重建时直接清池，让新行用当前配色重建一遍。
     */
    fun reset() {
        views.forEach { tv -> (tv.parent as? ViewGroup)?.removeView(tv) }
        views.clear()
    }

    /**
     * 预热。
     *
     * 池子平时是按需扩容的（见 [bind] 里的 while 循环），于是「空闲 → 第一次组合」
     * 那一帧要现场 new 若干个 TextView：每个都要查回退字体、设字号/内边距/点击监听，
     * 还要换一次 CJK 字体。实测这一次必然掉一帧，正好卡在用户按下第一个键的时刻。
     *
     * 改在键盘创建时先把格子建好（GONE 不占位、不测量文字），打字路径上就只剩「改文字」。
     * 预热时顺手把样式和 tag 一起置成普通候选，这样第一次真实绑定不会因为 tag 为空
     * 再走一遍 [styleChip]（查字体、画背景都是钱）。
     */
    fun prewarm(row: LinearLayout, count: Int) {
        while (views.size < count) {
            val tv = newView()
            styleChip(tv, ChipKind.CANDIDATE)
            // 占位标签：内容为空，真实绑定时只会走「改文本」这一条最便宜的分支
            tv.tag = ChipSpec("", -1, ChipKind.CANDIDATE)
            tv.visibility = View.GONE
            views.add(tv)
            row.addView(tv)
        }
    }

    /**
     * 把候选行刷成 [specs]。
     *
     * 原来每次按键都 removeAllViews() 再新建 8 个 TextView（每个都要设回退字体、
     * 字号、内边距、点击监听），整行重新 measure/layout。实测一次刷新 5~12ms，
     * 快速连打时就是肉眼可见的掉帧。改成复用后，只有文本或类型真的变了才动 View。
     */
    fun bind(row: LinearLayout, specs: List<ChipSpec>) {
        val tBind = System.nanoTime()
        // 冷路径（重试 / 纠错提示）塞进去的是一次性 View，先清掉非池成员
        for (i in row.childCount - 1 downTo 0) {
            val child = row.getChildAt(i)
            if (views.none { it === child }) row.removeViewAt(i)
        }
        // 池子里的 View 要挂到本行：不是本行的先从旧容器摘下来
        //（一个 View 只能有一个父容器，直接 addView 会抛 "already has a parent"）
        views.forEach { tv ->
            if (tv.parent !== row) {
                (tv.parent as? ViewGroup)?.removeView(tv)
                row.addView(tv)
            }
        }
        while (views.size < specs.size) {
            val tv = newView()
            views.add(tv)
            row.addView(tv)
        }
        specs.forEachIndexed { i, spec ->
            val tv = views[i]
            val prev = tv.tag as? ChipSpec
            if (prev == null || prev.kind != spec.kind) styleChip(tv, spec.kind)
            // 续写格显示时带一个 ✨，但 spec.text 本身保持干净，点击直接上屏。
            // 太长的续写只显示前 12 字：候选行是横向一条，放不下整句。
            val shown = when (spec.kind) {
                ChipKind.SMART ->
                    "✨ " + spec.text.take(12) + if (spec.text.length > 12) "…" else ""
                ChipKind.SMART_PENDING -> "✨ " + spec.text
                else -> spec.text
            }
            if (prev?.text != spec.text || prev?.kind != spec.kind) tv.text = shown
            tv.tag = spec
            if (tv.visibility != View.VISIBLE) tv.visibility = View.VISIBLE
        }
        // 这次用不到的格子藏起来（GONE 不占位，也不用销毁重建）
        for (i in specs.size until views.size) {
            val tv = views[i]
            if (tv.visibility != View.GONE) tv.visibility = View.GONE
        }
        Perf.mark("ui.chips", tBind)
    }

    /** 冷路径（部署失败/纠错/空态）用一次性 View，先把复用池摘下来再清空。 */
    fun clear(row: LinearLayout) {
        views.forEach { tv -> if (tv.parent === row) row.removeView(tv) }
        row.removeAllViews()
    }

    private fun newView(): TextView = TextView(context).apply {
        setOnClickListener { v ->
            val spec = v.tag as? ChipSpec ?: return@setOnClickListener
            onSpecClick(spec, v)
        }
        setOnLongClickListener { v ->
            val spec = v.tag as? ChipSpec ?: return@setOnLongClickListener false
            onSpecLongClick?.invoke(spec, v) ?: false
        }
    }

    private fun styleChip(tv: TextView, kind: Int) {
        val pal = palette()
        val phrase = kind == ChipKind.PHRASE
        val smart = kind == ChipKind.SMART || kind == ChipKind.SMART_PENDING
        // 占位格要「在场但不抢眼」：同一个 pill，压到半透明
        tv.alpha = if (kind == ChipKind.SMART_PENDING) 0.5f else 1f
        CjkFont.get(context)?.let { tv.typeface = it }
        if (phrase || smart) {
            // 短语候选比普通候选短小，字号跟着整体缩小一档，避免在 32dp 行里顶到边。
            // AI 续写用同一套 pill 样式，靠 ✨ 前缀和强调色区分——它比短语长，
            // 但字号一致更整齐，长出来的部分自然撑宽格子。
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            tv.setTextColor(pal.accent)
            tv.background = SkinDrawables.pillSoft(pal)
            tv.setPadding(dp(10), dp(4), dp(10), dp(4))
            tv.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
        } else {
            // 候选行高度从 34dp 收到 32dp（要跟编码行一起塞进 48dp），
            // 字号跟着 18sp → 15sp：15sp 在 32dp 里上下各留约 4dp，点按面积没缩水多少，
            // 但同样宽度能多塞一个半候选，长候选（整句）也不容易被裁。
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            tv.setTextColor(pal.onSurface)
            tv.background = null
            // 左右留白 + 最小宽度决定相邻候选的间距，收紧到 6dp/28dp
            tv.setPadding(dp(6), 0, dp(6), 0)
            // 按内容宽度排，长候选（整句）也完整显示，不再被等分挤压
            tv.minimumWidth = dp(28)
            tv.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        tv.gravity = Gravity.CENTER
        tv.maxLines = 1
        tv.isClickable = true
    }
}
