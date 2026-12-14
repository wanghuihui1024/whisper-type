package com.aiime.keyboard.ime

/**
 * AI 边打边补全：正在打拼音时，停一下就去问一句「这句话接下来写什么」，
 * 结果作为一个候选格挂在候选行最左边，点一下补上。
 *
 * 这一层只管「什么时候该问、什么时候该丢」——请求本身、调度、界面刷新
 * 全部通过 [Host] 注入，所以可以不碰 Android 直接单测。
 *
 * 几条硬规则（都是踩坑换来的）：
 * - 只在有前文时问：第一句话没有可供续写的上下文，问了也是瞎编；
 * - 组合串越长越没用（用户在挑字，不是需要续写），超过 [MAX_COMPOSING] 就不问；
 * - 两次请求至少隔 [MIN_INTERVAL_MS]，否则每按一个键就是一次计费请求；
 * - 每次真正发请求前先取消上一次的定时器，只保留最后一次停顿（debounce）；
 * - 结果回来时如果用户已经把这串打下去了（组合态变了），直接丢掉。
 */
class SmartCompose(private val host: Host, private val now: () -> Long = System::currentTimeMillis) {

    interface Host {
        /** 开关打开且确实有可用的服务商 */
        fun enabled(): Boolean

        /** 光标前已经上屏的文本（不含正在打的组合串） */
        fun contextBefore(): String

        /** 异步请求续写结果，回调可能在任意线程，也可能给 null */
        fun request(context: String, done: (String?) -> Unit)

        /** 补全结果变了（含变成 null），请候选栏刷一次 */
        fun onChanged(text: String?)

        fun schedule(delayMs: Long, task: () -> Unit)

        fun cancelScheduled()

        /**
         * 两次请求的最小间隔。
         *
         * 公共试用通道是「每 IP 45 秒一次」，而续写是「每停一下就想问」的高频动作，
         * 用 4 秒的间隔去撞它等于每次都在拿 402。间隔要跟着通道走，由实现方给。
         */
        fun minIntervalMs(): Long = SmartCompose.MIN_INTERVAL_MS
    }

    /** 当前可用的续写建议，null 表示没有 */
    var suggestion: String? = null
        private set

    /**
     * 已经排上队、正在等（或正在请求）。
     *
     * 界面上要能区分「还没有」和「正在问」：光看 [suggestion] 为空，用户
     * 没法判断是自己打得太快没触发，还是模型还没回来。等待时先挂一个淡的占位格。
     */
    var pending: Boolean = false
        private set

    /**
     * 上一次问回来的结果是空的：限流、断网、余额用尽都会走到这。
     *
     * 公共试用通道是「每 IP 45 秒一次」，而续写是每停顿一下就想问的动作，
     * 撞上 402 是常态而不是异常。用户看不到任何东西只会以为功能坏了，
     * 所以候选行要明说一句「通道忙」，几秒后自己消失。
     */
    var busy: Boolean = false
        private set

    /** 上一次真正发出请求的时刻，节流用 */
    private var lastRequestAt = 0L

    /** 请求序号：每次按键都推进，用来丢掉已经对不上当前输入的结果 */
    private var seq = 0

    /**
     * 每次组合态变化（或上屏）后调一次。
     *
     * @param composing 当前拼音组合串，空串表示没有在组合
     */
    fun onTyping(composing: String) {
        // 用户又动了键盘：不管这一轮能不能问，在途的请求都已经过期
        seq++
        // 又打字了就先收起「通道忙」，别让它挂在候选行上挡词
        if (busy) {
            busy = false
            host.cancelScheduled()
        }
        // 没在打拼音（刚上屏、正在选词结束后）就不需要续写：
        // 补全格挂在候选行里，只有组合态才看得见，提前请求纯属白花钱
        if (!host.enabled() || composing.isEmpty() || composing.length > MAX_COMPOSING) {
            clear()
            return
        }
        // 组合串一变，之前那条建议就对不上了，先撤掉——不能让用户点到过期的续写
        if (suggestion != null) {
            suggestion = null
            host.onChanged(null)
        }
        host.cancelScheduled()
        val context = host.contextBefore()
        if (context.trim().length < MIN_CONTEXT) {
            // 没有前文就不问：模型只会瞎编一句不相干的话
            if (pending) {
                pending = false
                host.onChanged(null)
            }
            return
        }
        if (!pending) {
            pending = true
            host.onChanged(null)
        }
        val wait = (lastRequestAt + host.minIntervalMs() - now()).coerceAtLeast(0L)
        host.schedule(wait + DEBOUNCE_MS) { fire(context) }
    }

    /** 上屏/收起键盘/切走时调，撤掉建议和待发请求 */
    fun clear() {
        host.cancelScheduled()
        seq++
        val had = suggestion != null || pending || busy
        suggestion = null
        pending = false
        busy = false
        if (had) host.onChanged(null)
    }

    /** 用户点了补全：取走文本并清空，避免连点重复补全 */
    fun take(): String? {
        val s = suggestion
        clear()
        return s
    }

    private fun fire(context: String) {
        lastRequestAt = now()
        val mine = seq
        host.request(context) { raw ->
            // 用户已经接着打字了：这一条对不上当前输入，连占位一起撤掉
            if (mine != seq) return@request
            pending = false
            val cleaned = clean(raw, context)
            suggestion = cleaned
            if (cleaned == null) {
                // 拿不到东西（限流 402 / 断网 / 余额用尽）：候选行说一句「通道忙」，
                // 过几秒自己收掉。只闪一下占位就消失，用户会以为功能没生效。
                busy = true
                host.onChanged(null)
                host.schedule(BUSY_MS) {
                    if (busy) {
                        busy = false
                        host.onChanged(null)
                    }
                }
            } else {
                host.onChanged(cleaned)
            }
        }
    }

    companion object {
        /** 停顿多久再问 */
        const val DEBOUNCE_MS = 600L

        /** 两次请求的最小间隔 */
        const val MIN_INTERVAL_MS = 4_000L

        /** 前文太短不划算：一个字也给不出有意义的续写 */
        const val MIN_CONTEXT = 2

        /** 组合串超过这个长度说明用户在挑字，不是想续写 */
        const val MAX_COMPOSING = 12

        /** 补全最多这么长，长了候选行放不下，也不像「续写」 */
        const val MAX_RESULT = 24

        /** 「通道忙」在候选行上挂多久 */
        const val BUSY_MS = 5_000L

        /**
         * 清洗模型返回：去掉整体引号、换行压平、超长截断，
         * 再去掉跟前文末尾重复的那一截（模型很爱把上文复述一遍再接）。
         */
        fun clean(raw: String?, context: String): String? {
            var s = raw?.trim().orEmpty()
            if (s.isEmpty()) return null
            s = s.replace("\r", "").replace("\n", " ").trim()
            s = s.trim('"', '\'', '“', '”', '‘', '’', '「', '」', '…', '。')
            s = s.trim()
            if (s.isEmpty()) return null
            // 复述上文：模型常把前文末尾抄一遍再接。前文长时只比尾部 20 字，
            // 从长到短找最长的重合前缀，命中就切掉。
            val tail = context.takeLast(20)
            for (n in minOf(tail.length, s.length) downTo 2) {
                val piece = tail.takeLast(n)
                if (s.startsWith(piece)) {
                    s = s.removePrefix(piece).trimStart('，', ',', '、', ' ')
                    break
                }
            }
            if (s.isEmpty()) return null
            if (s.length > MAX_RESULT) s = s.take(MAX_RESULT)
            return s
        }
    }
}
