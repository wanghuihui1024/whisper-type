package com.aiime.keyboard.ime

import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.aiime.keyboard.databinding.ViewKeyboardBinding

/**
 * 键盘内嵌面板的「抽屉」：开关、高度模式、对话框、文字样式。
 *
 * 问 AI、问一下 AI、剪贴板、编辑工具、候选网格、输入方案、账号、上下文——
 * 这些面板长得不一样，但打开方式完全一样：盖在键盘上、标题一行、内容区自己填。
 * 以前这套逻辑在服务里，四个面板各自调用，改尺寸要同时考虑四处的观感。
 *
 * ### 两种高度模式
 * [open] 的 `fitContent = true` 让面板贴着内容收，同时把键盘区藏掉——
 * 输入法窗口高度本来就是由内容撑的，工具面板这种固定短内容如果不收，
 * 就会在竖屏长屏上留出一大片空白（机型越高空白越大）。
 * 满屏面板（剪贴板 / AI 回答）则吃满键盘区，再让键盘层淡出：
 * 玻璃皮肤的底色带透明度，不淡出下面那三行文字就会和面板标题叠在一起。
 */
class ImePanel(private val host: Host) {

    interface Host {
        fun context(): android.content.Context
        fun binding(): ViewKeyboardBinding?
        fun dp(v: Int): Int

        /** 打开别的面板前先收掉问 AI 输入框，别两层叠着 */
        fun beforeOpen()

        fun accent(): Int
        fun onSurface(): Int

        /** 面板底部的操作按钮，样式和键盘工具键一致 */
        fun button(label: String, onClick: () -> Unit): TextView
    }

    /** 当前是否「高度贴内容」模式（工具面板用） */
    var fitsContent: Boolean = false
        private set

    fun open(title: String, fitContent: Boolean = false) {
        val b = host.binding() ?: return
        host.beforeOpen()
        b.panelTitle.text = title
        b.panelContent.removeAllViews()
        b.panelContent.minimumHeight = 0
        fitsContent = fitContent

        (b.panel.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.height = if (fitContent) ViewGroup.LayoutParams.WRAP_CONTENT
            else ViewGroup.LayoutParams.MATCH_PARENT
            b.panel.layoutParams = lp
        }
        b.kbColumn.visibility = if (fitContent) View.GONE else View.VISIBLE
        (b.panelScroll.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            if (fitContent) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.weight = 0f
            } else {
                lp.height = 0
                lp.weight = 1f
            }
            b.panelScroll.layoutParams = lp
        }
        b.panelScroll.isFillViewport = !fitContent
        b.panel.visibility = View.VISIBLE
        fadeBehind(!fitContent)
        AiImeService.markOverlay(true)
    }

    fun close() {
        val b = host.binding() ?: return
        b.panel.visibility = View.GONE
        // 还原成「吃满键盘区」的常态，否则再打开别的面板会继续贴着内容收
        b.kbColumn.visibility = View.VISIBLE
        fitsContent = false
        b.panelContent.minimumHeight = 0
        (b.panel.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT
            b.panel.layoutParams = lp
        }
        (b.panelScroll.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.height = 0
            lp.weight = 1f
            b.panelScroll.layoutParams = lp
        }
        b.panelScroll.isFillViewport = false
        fadeBehind(false)
        AiImeService.markOverlay(false)
    }

    /** 面板里的正文：小字、行距松一点，和键盘其它文案一致 */
    fun text(text: String, color: Int, sizeSp: Float): TextView = TextView(host.context()).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        setLineSpacing(host.dp(2).toFloat(), 1f)
    }

    /**
     * 键盘内面板版的「对话框」：标题 + 说明文字 + 一行操作按钮。
     *
     * IME 里弹系统 Dialog 会连撞两堵墙——Material 的主题校验、对话框的 window token。
     * 用键盘自己的面板承载提示和操作最稳，视觉上也和键盘一致。
     */
    fun dialog(title: String, message: String?, actions: List<Pair<String, () -> Unit>>) {
        val b = host.binding() ?: return
        open(title)
        if (!message.isNullOrBlank()) {
            b.panelContent.addView(
                text(message, host.onSurface(), 12.5f)
                    .apply { setPadding(0, host.dp(6), 0, host.dp(10)) }
            )
        }
        if (actions.isEmpty()) return
        val row = LinearLayout(host.context()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        actions.forEach { (label, action) ->
            row.addView(host.button(label) { action() })
        }
        b.panelContent.addView(row)
    }

    /** 满屏面板打开时把键盘层淡出，避免透出面板背景造成叠字 */
    private fun fadeBehind(open: Boolean) {
        val b = host.binding() ?: return
        val a = if (open) 0f else 1f
        b.statusBar.alpha = a
        b.suggestHeader.alpha = a
        b.suggestList.alpha = a
        // 键盘也一起淡：满屏面板压在它上面，透出来的键帽只会和面板文字抢版面
        b.keyboardPane.alpha = a
    }
}
