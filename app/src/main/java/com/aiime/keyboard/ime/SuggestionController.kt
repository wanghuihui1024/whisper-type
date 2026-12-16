package com.aiime.keyboard.ime

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.aiime.keyboard.Diag
import com.aiime.keyboard.R
import com.aiime.keyboard.ai.AiException
import com.aiime.keyboard.ai.AppScene
import com.aiime.keyboard.ai.ReplyEngine
import com.aiime.keyboard.ai.ScenePolicy
import com.aiime.keyboard.context.ScreenContextStore
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.theme.SkinDrawables
import com.aiime.keyboard.theme.SkinPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 建议卡片区：把「读到什么上下文 → 请求哪家模型 → 卡片怎么摆」收拢在一个类里。
 *
 * 从 [AiImeService] 搬出来的原因：这一段以前混着读屏判断、网络请求、View 创建和占位文案，
 * 改一处卡片样式要翻过几十行网络代码。现在边界是 [Host]：外面提供颜色/尺寸/容器和几个动作，
 * 里面只管状态与请求。上屏、长按菜单里的弹窗仍然留在服务那边（那是输入法的窗口层级问题）。
 */
class SuggestionController(
    private val context: Context,
    private val host: Host,
    private val scope: CoroutineScope
) {

    /** 输入法侧提供给卡片区的全部能力，刻意保持窄：容器、颜色、几个动作。 */
    interface Host {
        val palette: SkinPalette
        fun dp(v: Int): Int
        fun string(id: Int, vararg args: Any): String
        fun toast(text: String)
        fun list(): LinearLayout?
        fun progress(): View?
        fun tapFeedback(v: View)
        fun pick(text: String)
        fun replyActions(v: TextView)
        fun openSettings()
        fun draft(): String
        fun promptAccess(onProceed: () -> Unit)
        fun accessEnabled(): Boolean
        fun contextPlaceholderHint(): String
        fun contextHintAction(): (() -> Unit)?
        fun isSecureInput(): Boolean
        fun panelText(text: String, color: Int, sizeSp: Float): TextView
    }

    /** 当前是否正在请求（占位区据此决定要不要转圈） */
    var generating: Boolean = false
        private set

    /** 上一次生成时的屏幕签名：同一屏不重复请求 */
    var lastSignature: String? = null
        private set

    var suggestions: List<String> = emptyList()
        private set

    /** 换会话 / 清空上下文时调用 */
    fun reset() {
        suggestions = emptyList()
        lastSignature = null
    }

    fun generate(manual: Boolean, skipAccessCheck: Boolean = false) {
        if (host.list() == null) return
        if (generating) return
        // 安全输入模式（密码框 / 银行支付应用）：不读屏不请求，只解释为什么没有建议
        if (host.isSecureInput()) {
            placeholder(host.string(R.string.kb_secure_hint))
            return
        }
        val provider = Prefs.activeProvider()
        if (provider == null || !provider.ready) {
            setupPrompt()
            if (manual) host.toast(host.string(R.string.toast_need_key))
            return
        }
        // 手动点「重新生成」时检查可用性：没授权就引导，授权了但当前页没内容就提醒
        if (manual && !skipAccessCheck) {
            if (!host.accessEnabled()) {
                host.promptAccess { generate(manual = true, skipAccessCheck = true) }
                return
            }
            if (ScreenContextStore.current == null) {
                val blocked = ScreenContextStore.lastEmptyLabel
                host.toast(
                    if (blocked != null) host.string(R.string.kb_context_blocked_toast, blocked)
                    else host.string(R.string.kb_need_context)
                )
            }
        }
        val ctx = ScreenContextStore.current
        if (ctx == null && !manual) {
            placeholder(host.contextPlaceholderHint(), host.contextHintAction())
            return
        }
        val draft = host.draft()

        Diag.d(
            "generate manual=$manual provider=${provider.name}/${provider.model} " +
                "lines=${ctx?.lines?.size ?: 0} draft=${draft.take(30)}"
        )
        lastSignature = ctx?.signature
        generating = true
        host.progress()?.visibility = View.VISIBLE
        placeholder(host.string(R.string.kb_generating))

        scope.launch {
            val scene = ScenePolicy.of(ctx?.packageName, ctx?.appLabel)
            val result = runCatching {
                ReplyEngine.suggest(
                    provider, ctx, draft, Prefs.suggestCount,
                    Prefs.tone,
                    if (Prefs.sceneTone) scene else AppScene.OTHER
                )
            }
            generating = false
            host.progress()?.visibility = View.GONE
            result.onSuccess { list ->
                Diag.d("suggest ${list.size}: ${list.joinToString(" | ")}")
                suggestions = list
                show(list)
            }.onFailure { e ->
                Diag.e("generate failed", e)
                val msg = when (e) {
                    is AiException -> e.message
                    else -> e.message ?: "未知错误"
                }
                // 公共试用通道没有配额保障，被限流时要说清楚换哪条路，而不是甩一串 503
                val hint = if (provider.id == Prefs.ID_TRIAL && msg != null &&
                    (msg.contains("503") || msg.contains("429") || msg.contains("limit"))
                ) {
                    "\n\n试用 AI 正在限流。去「设置 → 模型服务商」配一个自己的模型，" +
                        "智谱 GLM 的 Flash 档免费，填个 Key 就能用。"
                } else {
                    ""
                }
                placeholder(host.string(R.string.toast_generate_failed, msg.toString()) + hint)
            }
        }
    }

    /** 一批建议：每条一张可点的卡片 */
    fun show(list: List<String>) {
        val container = host.list() ?: return
        container.removeAllViews()
        list.forEach { text -> container.addView(chip(text)) }
    }

    /**
     * 候选区占位文字。
     *
     * @param onClick 非空时在下面补一行可点的「去开启」。原来这里只有一段灰字说明，
     *                写完「点上方状态栏」就没下文了，用户还是找不到入口；另外说明文字
     *                会被 2 行截断，带入口的这种放宽到 4 行。
     */
    fun placeholder(text: String, onClick: (() -> Unit)? = null) {
        val container = host.list() ?: return
        container.removeAllViews()
        host.progress()?.visibility = if (generating) View.VISIBLE else View.GONE
        container.addView(TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(host.palette.muted)
            setPadding(host.dp(4), host.dp(8), host.dp(8), host.dp(8))
            maxLines = if (onClick == null) 2 else 4
            ellipsize = TextUtils.TruncateAt.END
        })
        if (onClick != null) {
            container.addView(
                host.panelText(host.string(R.string.kb_go_enable), host.palette.accent, 12f).apply {
                    setPadding(host.dp(4), 0, host.dp(8), host.dp(6))
                    isClickable = true
                    setOnClickListener { onClick() }
                }
            )
        }
    }

    /**
     * 新用户还没有可用模型时，给一张能点的卡片。
     * 只写一行灰字的话，没人知道该去哪儿填 Key —— 键盘上没有别的设置入口。
     */
    fun setupPrompt() {
        val container = host.list() ?: return
        container.removeAllViews()
        host.progress()?.visibility = View.GONE

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = SkinDrawables.cardClick(host.palette)
            setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12))
            isClickable = true
            setOnClickListener { host.openSettings() }
        }
        card.addView(TextView(context).apply {
            text = host.string(R.string.kb_setup_title)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(host.palette.onSurface)
            typeface = Typeface.DEFAULT_BOLD
        })
        card.addView(TextView(context).apply {
            text = host.string(R.string.kb_setup_body)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(host.palette.muted)
            setLineSpacing(host.dp(2).toFloat(), 1f)
            setPadding(0, host.dp(5), 0, 0)
        })
        card.addView(TextView(context).apply {
            text = host.string(R.string.kb_setup_also)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(host.palette.muted)
            setPadding(0, host.dp(5), 0, 0)
        })
        card.addView(TextView(context).apply {
            text = host.string(R.string.kb_setup_action)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(host.palette.accent)
            setPadding(0, host.dp(9), 0, 0)
        })
        container.addView(card)
    }

    /** 就地把这一条回复替换成改写版；失败保持原样 */
    fun rewrite(view: TextView, instruction: String) {
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) {
            host.toast(host.string(R.string.voice_need_provider))
            return
        }
        val original = view.text.toString()
        view.alpha = 0.5f
        scope.launch {
            val result = runCatching {
                ReplyEngine.rewrite(provider, original, instruction)
            }.getOrNull()
            view.alpha = 1f
            if (!result.isNullOrBlank()) view.text = result
            else host.toast(host.string(R.string.voice_failed))
        }
    }

    private fun chip(text: String): TextView = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setTextColor(host.palette.onSurface)
        background = SkinDrawables.chip(host.palette)
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setPadding(host.dp(14), host.dp(10), host.dp(14), host.dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = host.dp(6) }
        setOnClickListener {
            host.tapFeedback(it)
            host.pick(this.text.toString())
        }
        setOnLongClickListener {
            host.replyActions(this)
            true
        }
    }
}
