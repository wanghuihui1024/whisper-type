package com.aiime.keyboard.ime

import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import com.aiime.keyboard.R
import com.aiime.keyboard.ai.AccountCache
import com.aiime.keyboard.ai.AiClient
import com.aiime.keyboard.ai.ZhipuVisionOcr
import com.aiime.keyboard.context.ScreenContextStore
import com.aiime.keyboard.context.ScreenReaderService
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.databinding.ViewKeyboardBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 键盘顶部两行状态：[第一行]读到了什么内容，[第二行]三个功能各跑哪个模型。
 *
 * 这里只做「把当前状态翻译成文字」，不发请求、不改设置 —— 唯一有副作用的是
 * [refreshAccount]，它在后台补一次余额信息，失败就静默。
 */
class StatusRail(private val host: Host) {

    interface Host {
        fun binding(): ViewKeyboardBinding?
        fun context(): android.content.Context
        fun string(id: Int, vararg args: Any): String
        fun muted(): Int
        fun connected(): Boolean
        fun secureInput(): Boolean
        fun openAccessibility()
        fun scope(): CoroutineScope
        fun handwritingProvider(): com.aiime.keyboard.data.Provider?
    }

    /** 第二行是轮播的，记住当前停在第几帧。 */
    var frame = 0

    /** 状态栏一行短提示：读什么 + 读完做什么，读不到时直说缺无障碍 */
    fun hint(): String = host.string(
        if (host.connected()) R.string.kb_need_context else R.string.kb_need_accessibility
    )

    /** 候选区占位：给完整解释 */
    fun placeholderHint(): String {
        // 应用屏蔽了读屏（微信 8.0.52+）：占位也不能再写「切到聊天页即可生效」这种空话
        val blocked = ScreenContextStore.lastEmptyLabel
        if (blocked != null && host.connected()) return host.string(R.string.kb_context_blocked, blocked)
        return host.string(
            if (host.connected()) R.string.kb_need_context_body else R.string.kb_need_accessibility_body
        )
    }

    /**
     * 占位提示右侧要不要给「去开启」入口：
     * 只有无障碍没开时才给 —— 已经开了只是暂时没读到内容，点了也没地方可去。
     */
    fun hintAction(): (() -> Unit)? =
        if (host.connected()) null else ({ host.openAccessibility() })

    fun updateContext() {
        val b = host.binding() ?: return
        // 安全输入模式：不读屏，状态栏直接说明原因
        if (host.secureInput()) {
            b.ctxText.text = host.string(R.string.ctx_secure)
            b.ctxDot.setBackgroundResource(R.drawable.bg_dot_off)
            return
        }
        // 没开读屏权限时，顶行直接说明「点这里开启」，比干等上下文有用
        if (!ScreenReaderService.isEnabled(host.context())) {
            b.ctxText.text = host.string(R.string.ctx_need_access)
            b.ctxDot.setBackgroundResource(R.drawable.bg_dot_off)
            return
        }
        // 用户自己关了「允许读取屏幕内容」：前台是什么都读不到，先说清是这个原因
        if (!Prefs.captureEnabled) {
            b.ctxText.text = host.string(R.string.ctx_capture_off)
            b.ctxDot.setBackgroundResource(R.drawable.bg_dot_off)
            return
        }
        val ctx = ScreenContextStore.current
        if (ctx == null) {
            // 系统没给截图能力：更新后无障碍服务没重新绑定，得让用户关一次再开
            if (ScreenContextStore.screenshotBlocked) {
                b.ctxText.text = host.string(R.string.ctx_recap)
                b.ctxDot.setBackgroundResource(R.drawable.bg_dot_off)
                return
            }
            // 扫过了但一个字都没拿到：目标应用把节点树藏了（微信 8.0.52 起）。
            // 这时还显示「读聊天内容后自动生成回复」就是假承诺，直说读不到。
            val blocked = ScreenContextStore.lastEmptyLabel
            b.ctxText.text =
                if (blocked != null) host.string(R.string.ctx_blocked, blocked) else hint()
            b.ctxDot.setBackgroundResource(
                if (blocked != null) R.drawable.bg_dot_off else R.drawable.bg_dot
            )
            return
        }
        b.ctxDot.setBackgroundResource(R.drawable.bg_dot)
        // 整条交给 TextView：最多三行，放不下的由 ellipsize 显示省略号（不在这里硬截字）
        b.ctxText.text = if (ctx.lines.isEmpty()) ctx.appLabel else "${ctx.appLabel} · ${ctx.lastLine}"
    }

    /** 状态栏第二行的一帧：前缀（淡化） + 正文 + 是否已配置好 */
    private data class Frame(val prefix: String, val body: String, val ready: Boolean)

    /**
     * 三个功能各跑各的模型，一行塞不下，所以轮播：
     * AI 用 Provider.model，语音转文字用 asrModelName，
     * 手写优先百度 OCR（配了 AK/SK 才算），否则复用智谱视觉模型。
     */
    private fun frames(): List<Frame> {
        val provider = Prefs.activeProvider()
        val usable = provider != null && provider.ready
        val unset = host.string(R.string.kb_model_unset)
        // 账号名只是简称（「试用 AI」「智谱」），完整模型 ID 才是用户真正要看的：
        // 同一个服务商能配多个模型，光看简称分不出当前跑的是哪一档。
        val name = provider?.name.orEmpty()
        val balance = provider?.let { AccountCache.get(it.id)?.balanceText }
        val tail = if (!balance.isNullOrBlank()) " · $balance" else ""

        val ai = Frame(
            host.string(R.string.kb_model_prefix),
            if (usable) "$name · ${provider!!.model}$tail" else unset,
            usable
        )
        val asrReady = usable && provider!!.asrModelName.isNotBlank()
        val voice = Frame(
            host.string(R.string.kb_model_voice_prefix),
            if (asrReady) "$name · ${provider!!.asrModelName}$tail" else unset,
            asrReady
        )
        val baidu = Prefs.handwritingAk.isNotBlank() && Prefs.handwritingSk.isNotBlank()
        val hwProvider = host.handwritingProvider()
        val hw = Frame(
            host.string(R.string.kb_model_hw_prefix),
            when {
                baidu -> host.string(R.string.kb_hw_model_baidu)
                hwProvider != null -> "$name · ${ZhipuVisionOcr.MODEL}$tail"
                else -> unset
            },
            baidu || hwProvider != null
        )
        return listOf(ai, voice, hw)
    }

    fun updateAccount() {
        val b = host.binding() ?: return
        val list = frames()
        val f = list[frame % list.size]
        // 前缀只淡化颜色，字号与模型名一致
        b.accText.text = SpannableStringBuilder().apply {
            append(f.prefix)
            val end = length
            append(f.body)
            setSpan(
                ForegroundColorSpan(host.muted()), 0, end,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        // 没配好的一帧加粗：轮播时一眼能分清「哪个功能还没通」
        b.accText.typeface = if (f.ready) Typeface.DEFAULT else Typeface.DEFAULT_BOLD
        // 提示可点：三帧轮播容易被当成静态文字，不点开就不知道这里能进账号面板
        b.accText.contentDescription = f.prefix + f.body
    }

    fun refreshAccount() {
        val provider = Prefs.activeProvider() ?: return
        if (!provider.ready) return
        if (AccountCache.get(provider.id) != null) {
            updateAccount()
            return
        }
        host.scope().launch {
            val info = withContext(Dispatchers.IO) {
                runCatching { AiClient.fetchAccount(provider) }.getOrNull()
            } ?: return@launch
            AccountCache.put(provider.id, info)
            updateAccount()
        }
    }
}
