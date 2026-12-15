package com.aiime.keyboard.ime

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.aiime.keyboard.R
import com.aiime.keyboard.data.ClipHistory
import com.aiime.keyboard.data.ClipItem
import com.aiime.keyboard.theme.SkinDrawables
import com.aiime.keyboard.theme.SkinPalette

/**
 * 剪贴板面板：最近复制的内容按时间倒序排列，点一下粘贴，长按置顶 / 删除。
 *
 * 从 [AiImeService] 搬出来的原因：它只往工具面板的内容区里塞卡片，不碰键盘绘制、候选栏和语音；
 * 面板容器、对话框这些输入法的窗口能力通过 [Host] 借，这里只负责列表长什么样。
 */
class ClipboardPanel(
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
        fun open(title: String)
        fun close()
        fun tapFeedback(v: View)
        fun toast(text: String)
        /** 关面板 → 稍等一拍把文字打进宿主输入框（面板显示期间输入法已失焦） */
        fun pasteAfterClose(text: String)
        fun choices(title: String, subtitle: String, items: List<Pair<String, () -> Unit>>)
        /** 打开面板时抓一次系统剪贴板（输入法在前台，才能读到验证码这类敏感内容） */
        fun refreshClipboard()
    }

    fun show() {
        // 先抓当前系统剪贴板再取列表：刚复制的验证码即使被后台监听漏掉，这里也能补进来
        host.refreshClipboard()
        host.open(host.string(R.string.clip_title))
        val content = host.content() ?: return

        val items = ClipHistory.allItems()
        if (items.isEmpty()) {
            content.addView(
                host.text(host.string(R.string.clip_empty), host.palette.onSurface, 13f)
                    .apply { setPadding(0, host.dp(12), 0, host.dp(4)) }
            )
            content.addView(
                host.text(host.string(R.string.clip_empty_sub), host.palette.muted, 11.5f)
            )
            return
        }

        // 顶部操作行：左侧条数提示，右侧「清空」小按钮，两者留出间距
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = host.dp(10) }
        }
        topRow.addView(
            host.text(
                host.string(R.string.clip_count_hint, items.size),
                host.palette.muted, 11f
            ),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        // 清空按钮不用等分键样式：那是铺满整行的键盘键，塞在行尾会跟左侧文字贴死，
        // 也会和下面的内容卡片挤在一起。这里用自适应宽度的小按钮，并留出左右间距。
        topRow.addView(
            TextView(context).apply {
                text = host.string(R.string.clip_clear_unpinned)
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(host.palette.muted)
                background = SkinDrawables.key(host.palette)
                setPadding(host.dp(12), host.dp(6), host.dp(12), host.dp(6))
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = host.dp(12) }
                setOnClickListener {
                    host.tapFeedback(it)
                    ClipHistory.clearUnpinned()
                    show()
                }
            }
        )
        content.addView(topRow)

        items.forEach { item -> content.addView(card(item)) }
    }

    /** 时间戳转「刚刚 / N 分钟前 / N 小时前」 */
    private fun age(at: Long): String {
        val min = (System.currentTimeMillis() - at) / 60000
        return when {
            min < 1 -> host.string(R.string.clip_just_now)
            min < 60 -> host.string(R.string.clip_minutes_ago, min.toInt())
            min < 60 * 24 -> host.string(R.string.clip_hours_ago, (min / 60).toInt())
            else -> {
                val d = java.util.Date(at)
                java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()).format(d)
            }
        }
    }

    private fun card(item: ClipItem): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_key)
            setPadding(host.dp(12), host.dp(9), host.dp(12), host.dp(8))
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = host.dp(5) }
        }
        card.addView(TextView(context).apply {
            text = item.text.replace("\n", " ").let {
                if (it.length > 80) it.take(80) + "…" else it
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(context, R.color.on_surface))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        card.addView(TextView(context).apply {
            text = if (item.pinned) "★ ${age(item.at)}" else age(item.at)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(
                ContextCompat.getColor(
                    context,
                    if (item.pinned) R.color.accent else R.color.muted
                )
            )
            setPadding(0, host.dp(3), 0, 0)
        })

        card.setOnClickListener { v ->
            host.tapFeedback(v)
            host.pasteAfterClose(item.text)
        }
        card.setOnLongClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            host.choices(
                host.string(R.string.clip_title),
                item.text.replace("\n", " ").take(50),
                listOf(
                    host.string(if (item.pinned) R.string.clip_unpin else R.string.clip_pin) to {
                        ClipHistory.togglePin(item.text)
                        show()
                    },
                    host.string(R.string.clip_delete) to {
                        ClipHistory.remove(item.text)
                        show()
                    }
                )
            )
            true
        }
        return card
    }
}
