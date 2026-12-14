package com.aiime.keyboard.ime

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.aiime.keyboard.Diag
import com.aiime.keyboard.R
import com.aiime.keyboard.ai.BaiduOcr
import com.aiime.keyboard.ai.ZhipuVisionOcr
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.Provider
import com.aiime.keyboard.data.ProviderType
import com.aiime.keyboard.theme.SkinDrawables
import com.aiime.keyboard.theme.SkinPalette
import com.aiime.keyboard.ui.HandwritingView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 手写面板：一块画布 + 撤销/清空/关闭/识别四个按钮，识别后把文字上屏。
 *
 * 从 [AiImeService] 搬出来的原因：它自己就是一棵完整的视图树（插入 kbColumn、与键盘层互斥、
 * 识别时还要管配置检查），和键盘绘制、候选栏没有共享状态。外面只需要告诉它「现在要不要显示」，
 * 以及两个动作：让键盘层让位、识别完把文字上屏。
 */
class HandwritingPanel(
    private val context: Context,
    private val host: Host,
    private val scope: CoroutineScope
) {

    interface Host {
        val palette: SkinPalette
        fun dp(v: Int): Int
        fun string(id: Int, vararg args: Any): String
        /** 统一风格的胶囊按钮（和问 AI 面板共用同一套样式） */
        fun button(label: String, accent: Boolean = false, onClick: () -> Unit): TextView
        fun toast(text: String)
        fun openKeySettings()
        fun commit(text: String)
        fun setKeyboardLayerVisible(visible: Boolean)
        fun onBarSwap(showBar: Boolean)
        fun refreshCandidates()
    }

    var pane: FrameLayout? = null
        private set
    var canvas: HandwritingView? = null
        private set

    private var entry: TextView? = null
    private var recognizing = false

    val isShowing: Boolean get() = pane?.visibility == View.VISIBLE

    /** 工具栏上那个「手写 / 手写中」按钮 */
    fun bindEntry(btn: TextView) {
        entry = btn
        btn.setOnClickListener { toggle() }
        updateEntry(false)
    }

    /** 把画布面板插到键盘层前面（同层级，靠 visibility 互斥） */
    fun setup(kbColumn: LinearLayout, keyboardPane: View) {
        val dp = host::dp
        val pal = host.palette

        val pane = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            visibility = View.GONE
            setBackgroundColor(pal.surface)
        }
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        column.addView(TextView(context).apply {
            text = host.string(R.string.hw_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(pal.muted)
            setPadding(dp(12), dp(6), dp(12), dp(2))
        })

        val canvas = HandwritingView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(190)
            ).apply {
                marginStart = dp(12)
                marginEnd = dp(12)
                topMargin = dp(6)
            }
            onStrokesChanged = { }
        }

        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), 0)
        }
        buttons.addView(host.button(host.string(R.string.hw_undo)) { canvas.undo() }, buttonParams())
        buttons.addView(host.button(host.string(R.string.hw_clear)) { canvas.clear() }, buttonParams())
        buttons.addView(host.button(host.string(R.string.hw_close)) { toggle(false) }, buttonParams())
        buttons.addView(
            host.button(host.string(R.string.hw_recognize), accent = true) { recognize() },
            buttonParams()
        )

        column.addView(canvas)
        column.addView(buttons)
        pane.addView(
            column,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        this.pane = pane
        this.canvas = canvas
        val idx = kbColumn.indexOfChild(keyboardPane)
        kbColumn.addView(pane, if (idx >= 0) idx else kbColumn.childCount)
    }

    fun toggle(show: Boolean = !isShowing, skipConfigCheck: Boolean = false) {
        val pane = pane ?: return
        if (show && !skipConfigCheck && !ready()) return
        pane.visibility = if (show) View.VISIBLE else View.GONE
        updateEntry(show)
        host.setKeyboardLayerVisible(!show)
        if (show) {
            // 候选栏所在的整层让位给状态行（不再改 visibility：改 visibility 会触发 relayout，
            // 而且候选栏在 SwapHost 里是常驻层，藏掉会留下 alpha 切换状态不一致）
            host.onBarSwap(false)
            canvas?.clear()
        } else {
            host.refreshCandidates()
        }
    }

    /** 手写按钮要能一眼看出当前在不在手写模式：选中态用强调色胶囊 + 文本「手写中」。 */
    fun updateEntry(active: Boolean) {
        val btn = entry ?: return
        val pal = host.palette
        btn.text = host.string(if (active) R.string.hw_entry_active else R.string.hw_entry)
        btn.setTextColor(if (active) pal.accent else pal.muted)
        btn.background = if (active) SkinDrawables.hwActive(pal) else null
    }

    /**
     * 手写有两条路：百度 OCR（AK/SK），或复用当前智谱通道的 Key 走视觉模型。
     * 百度优先——用户专门配过 AK/SK 就说明他要走那条；没配才用 AI 通道兜底。
     */
    private fun visionProvider(): Provider? = visionProvider(Prefs.activeProvider())

    private fun ready(): Boolean {
        if (Prefs.handwritingAk.isNotBlank() && Prefs.handwritingSk.isNotBlank()) return true
        if (visionProvider() != null) return true
        host.toast(host.string(R.string.hw_need_key))
        host.openKeySettings()
        return false
    }

    private fun recognize() {
        val canvas = canvas ?: return
        if (recognizing) return
        if (canvas.isEmpty()) {
            host.toast(host.string(R.string.hw_empty))
            return
        }
        if (!ready()) {
            toggle(false)
            return
        }
        val baiduReady = Prefs.handwritingAk.isNotBlank() && Prefs.handwritingSk.isNotBlank()
        val ak = Prefs.handwritingAk
        val sk = Prefs.handwritingSk
        val vision = if (baiduReady) null else visionProvider()
        recognizing = true
        host.toast(host.string(R.string.hw_recognizing))
        val bitmap = canvas.exportBitmap()
        scope.launch {
            val result = runCatching {
                if (vision != null) ZhipuVisionOcr.recognize(vision, bitmap)
                else BaiduOcr.recognize(ak, sk, bitmap)
            }
            recognizing = false
            result.onSuccess { text ->
                if (text.isBlank()) {
                    host.toast(host.string(R.string.hw_failed, "没识别出文字"))
                    return@onSuccess
                }
                host.commit(text)
                canvas.clear()
                toggle(false)
            }.onFailure { e ->
                Diag.e("handwriting failed", e)
                host.toast(host.string(R.string.hw_failed, e.message ?: "未知错误"))
            }
        }
    }

    /** 面板底部按钮的统一布局参数：等分宽度 + 左右 4dp 间距。 */
    private fun buttonParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, host.dp(36), 1f).apply {
            marginStart = host.dp(4)
            marginEnd = host.dp(4)
        }

    companion object {
        /** 哪个通道能跑手写识别：只认智谱（bigmodel）系，别家没有视觉模型可复用 */
        fun visionProvider(p: Provider?): Provider? = p?.takeIf {
            it.ready && it.apiKey.isNotBlank() &&
                (it.type == ProviderType.ZHIPU || it.baseUrl.contains("bigmodel.cn", ignoreCase = true))
        }
    }
}
