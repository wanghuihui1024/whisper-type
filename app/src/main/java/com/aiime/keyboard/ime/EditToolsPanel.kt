package com.aiime.keyboard.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.aiime.keyboard.R
import com.aiime.keyboard.theme.SkinDrawables
import com.aiime.keyboard.theme.SkinPalette

/**
 * 编辑工具面板：问一下 AI / 基础编辑六键 / AI 改写四键。
 *
 * 从 [AiImeService] 搬出来的原因：它只往工具面板的内容区里塞按钮，编辑动作本身
 * （选中、复制、粘贴、光标移动、改写）都还留在服务里，通过 [Host] 借。
 */
class EditToolsPanel(
    private val context: Context,
    private val host: Host
) {

    interface Host {
        val palette: SkinPalette
        fun dp(v: Int): Int
        fun string(id: Int, vararg args: Any): String
        /** 小号说明文字 */
        fun text(text: String, color: Int, sizeSp: Float): TextView
        /** 工具面板的内容容器；面板没开时为 null */
        fun content(): LinearLayout?
        /** 打开面板，高度跟着内容走（工具面板是短面板） */
        fun openFit(title: String)
        fun panelVisible(): Boolean
        fun close()
        fun tapFeedback(v: View)
        /** 宿主输入框里选中的文字，没选中就是空串 */
        fun selectedText(): String
        /** 关面板后打开键盘内嵌的提问框（由 Host 负责延时，避免面板变形时抢焦点） */
        fun openAsk(question: String)
        /** 长按「问一下 AI」：直接拿宿主内容提问，换成流式回答面板 */
        fun askAi()
        fun selectAll()
        fun copy()
        fun paste()
        fun clear()
        fun moveCursor(steps: Int)
        fun canUndo(): Boolean
        fun undo()
        fun rewrite(instruction: String)
        /** 宿主输入框连接是否还在；切了 App 就会断，此时动作要延后执行 */
        fun hasConnection(): Boolean
    }

    private val handler = Handler(Looper.getMainLooper())

    fun show() {
        host.openFit(host.string(R.string.tools_title))
        val content = host.content() ?: return

        // 问一下 AI 放最上面：这是最常用的一项，不该让人往下翻
        val askRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        askRow.addView(toolButton(host.string(R.string.ask_ai_entry)) {
            // 点击：在键盘内部开一个输入框，问题在这里打，与宿主输入框无关。
            // 宿主框里若选中了文字，顺手带过去当问题，省一次复制粘贴。
            val sel = host.selectedText().trim()
            // 目标页面本身是「提问面板 + 键盘」，必须让键盘区回来，所以这里照旧先收掉工具面板
            host.close()
            handler.postDelayed({ host.openAsk(sel) }, 350)
        }.apply {
            // 长按：不打开输入框，直接拿宿主输入框里的内容提问（流式回答面板）
            setOnLongClickListener {
                // 回答面板自己就是一块面板，直接换成它，不用先退回键盘
                host.askAi()
                true
            }
        })
        content.addView(askRow)
        content.addView(
            host.text(host.string(R.string.ask_ai_howto), host.palette.muted, 11f)
                .apply { setPadding(host.dp(4), host.dp(6), host.dp(4), 0) }
        )

        content.addView(
            host.text(host.string(R.string.tools_section_basic), host.palette.muted, 11f)
                .apply { setPadding(0, host.dp(14), 0, host.dp(6)) }
        )
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, host.dp(8), 0, 0)
        }
        // 全部按钮都留在面板里执行：面板每秒都在用，一点就弹回键盘等于把人往外赶。
        // 光标键尤其明显——连按三下就得重开三次面板。
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            host.string(R.string.tools_select_all) to { host.selectAll() },
            host.string(R.string.tools_copy) to { host.copy() },
            host.string(R.string.tools_paste) to { host.paste() },
            host.string(R.string.tools_clear) to { host.clear() },
            // 光标左右移：原来挂在候选栏里，候选栏改成单行后位置让给了候选本身。
            // 用两字文字而不是箭头：等分布的键一格约 57dp，四字会折行，箭头又看不出是干什么的。
            host.string(R.string.tools_cursor_left) to { host.moveCursor(-1) },
            host.string(R.string.tools_cursor_right) to { host.moveCursor(1) }
        )
        // 撤销上屏：3 秒内有效，过期就不列出来，免得点了没反应
        if (host.canUndo()) {
            actions.add(host.string(R.string.tools_undo) to { host.undo() })
        }
        val undoLabel = host.string(R.string.tools_undo)
        actions.forEach { (label, action) ->
            row.addView(toolButton(label) {
                // 撤销点完这一项就该消失，所以事后整块重画；其余动作直接就地执行
                runInPanel(refresh = label == undoLabel, action = action)
            })
        }
        content.addView(row)

        // AI 改写：作用于选中文字，没选中就作用于整段
        content.addView(
            host.text(host.string(R.string.ai_rewrite_title), host.palette.muted, 11f)
                .apply { setPadding(0, host.dp(14), 0, host.dp(6)) }
        )
        val aiRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        listOf(
            host.string(R.string.ai_polish) to host.string(R.string.ai_ask_polish),
            host.string(R.string.ai_shorten) to host.string(R.string.ai_ask_shorten),
            host.string(R.string.ai_expand) to host.string(R.string.ai_ask_expand),
            host.string(R.string.ai_formal) to host.string(R.string.ai_ask_formal)
        ).forEach { (label, ask) ->
            aiRow.addView(toolButton(label) {
                // 留在面板里改：改完直接替换宿主输入框的文字，面板不闪
                runInPanel { host.rewrite(ask) }
            })
        }
        content.addView(aiRow)
        // 剪贴板不在这里重复放：工具栏已有独立图标入口
        content.addView(
            host.text(host.string(R.string.tools_footer_hint), host.palette.muted, 11f)
                .apply { setPadding(host.dp(4), host.dp(18), host.dp(4), host.dp(4)) }
        )
    }

    /**
     * 面板里的按钮统一走这里：面板不收，动作就地作用于宿主输入框。
     *
     * 以前是「先关面板、等 350ms 再执行」，防止个别 App 在输入法窗口变形后重建
     * InputConnection 导致 commitText 打空。实测面板开着时连接一直是活的，所以改成
     * 就地执行；只有连接真的没了（切了 App / 输入框被移除）才退回老做法兜底。
     *
     * @param refresh 动作会改变面板内容（如撤销按钮用完即失效）时重画面板
     */
    private fun runInPanel(refresh: Boolean = false, action: () -> Unit) {
        if (!host.hasConnection()) {
            host.close()
            handler.postDelayed(action, 350)
            return
        }
        action()
        if (refresh && host.panelVisible()) show()
    }

    private fun toolButton(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(host.palette.onSurface)
        background = SkinDrawables.key(host.palette)
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(0, host.dp(48), 1f).apply {
            marginStart = host.dp(4)
            marginEnd = host.dp(4)
        }
        setOnClickListener {
            host.tapFeedback(it)
            onClick()
        }
    }
}
