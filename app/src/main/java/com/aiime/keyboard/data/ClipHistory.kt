package com.aiime.keyboard.data

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build

/** 一条剪贴板历史。at 是进入历史的时间，pinned 表示置顶（清空/超限时保留）。 */
data class ClipItem(
    val text: String,
    val at: Long,
    val pinned: Boolean = false
)

/**
 * 剪贴板历史：进程内保留最近若干条文本。
 *
 * 只存内存不落盘，避免把用户复制的密码、验证码之类长期留在磁盘上。
 * 输入法作为前台应用时才能读到剪贴板，后台读会被系统拦。
 */
object ClipHistory {

    private const val MAX = 30

    /** 落盘时的条数 / 单条长度上限：加密 SharedPreferences 不适合存大块文本 */
    private const val PERSIST_MAX = 20
    private const val PERSIST_TEXT_MAX = 2000

    private val items = ArrayDeque<ClipItem>()
    private var listener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var manager: ClipboardManager? = null

    /**
     * 安全输入模式下暂停记录（密码/验证码/银行支付界面）。
     * 由 AiImeService 在输入会话切换时置位，避免把敏感剪贴板内容写进历史。
     */
    @Volatile
    var paused: Boolean = false

    /** 在输入法启动时挂一次监听，之后系统剪贴板变化会自动进历史 */
    fun attach(context: Context) {
        if (listener != null) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        manager = cm
        // 开了「保留到下次」就先把手里的历史捞回来，再挂监听——
        // 顺序反了的话，挂上时抓到的那条会被随后 load 的清空覆盖掉
        load()
        val l = ClipboardManager.OnPrimaryClipChangedListener {
            if (paused) return@OnPrimaryClipChangedListener
            readCurrent(cm)?.let { add(it) }
        }
        cm.addPrimaryClipChangedListener(l)
        listener = l
        // 挂上时先抓一次当前内容（安全模式下不抓）
        if (!paused) readCurrent(cm)?.let { add(it) }
    }

    /**
     * 从加密存储恢复历史（只有开了「保留到下次」才存过东西）。
     * 30 条 × 4KB 全塞进 SharedPreferences 太大，落盘时统一截到 20 条 / 2000 字。
     */
    private fun load() {
        if (!Prefs.clipPersist) return
        val raw = Prefs.clipHistoryRaw
        if (raw.isBlank()) return
        runCatching {
            val arr = org.json.JSONArray(raw)
            val restored = ArrayList<ClipItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("t")
                if (t.isNotBlank()) {
                    restored.add(ClipItem(t, o.optLong("at"), o.optBoolean("p")))
                }
            }
            if (restored.isNotEmpty()) {
                items.clear()
                restored.forEach { items.addLast(it) }
            }
        }
    }

    /** 落盘：只在用户开了开关时写，且写的是快照，不阻塞添加 */
    private fun persist() {
        if (!Prefs.clipPersist) return
        runCatching {
            val arr = org.json.JSONArray()
            items.take(PERSIST_MAX).forEach { item ->
                arr.put(
                    org.json.JSONObject()
                        .put("t", item.text.take(PERSIST_TEXT_MAX))
                        .put("at", item.at)
                        .put("p", item.pinned)
                )
            }
            Prefs.clipHistoryRaw = arr.toString()
        }
    }

    fun detach() {
        val cm = manager
        val l = listener
        if (cm != null && l != null) {
            runCatching { cm.removePrimaryClipChangedListener(l) }
        }
        listener = null
        manager = null
    }

    /** allowSensitive：后台监听不主动收集敏感内容；用户点开面板时破例允许一次。 */
    private fun readCurrent(cm: ClipboardManager, allowSensitive: Boolean = false): String? =
        cm.primaryClip?.let { textFromClip(it, allowSensitive) }

    /**
     * 从 ClipData 取纯文本。allowSensitive=false 时跳过系统标记为敏感的内容；
     * 用户主动打开面板时传 true，让短信验证码这类内容能进历史。
     */
    internal fun textFromClip(clip: ClipData, allowSensitive: Boolean): String? {
        if (clip.itemCount == 0) return null
        if (!allowSensitive && isSensitive(clip)) return null
        return clip.getItemAt(0).coerceToText(null as Context?)
            ?.toString()?.takeIf { it.isNotBlank() }
    }

    private fun isSensitive(clip: ClipData): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val desc = clip.description ?: return false
        return runCatching {
            desc.extras?.getBoolean(ClipDescriptionExtraSensitive) ?: false
        }.getOrDefault(false)
    }

    /** ClipboardDescription.EXTRA_IS_SENSITIVE 的字面值，避免 minSdk 兼容问题 */
    private const val ClipDescriptionExtraSensitive = "android.content.extra.IS_SENSITIVE"

    /**
     * 用户主动打开剪贴板面板时抓取系统当前内容。
     *
     * 为什么不能只靠 [attach] 的后台监听：Android 13+ 给短信验证码剪贴板打上
     * EXTRA_IS_SENSITIVE 标记，后台监听为避免收密码会跳过这类内容，
     * 结果就是「刚复制的验证码在剪贴板面板里找不到」。用户点开面板本身就是
     * 明确的粘贴意图，这一刻放行一次敏感内容，让验证码能进来。
     *
     * 安全输入模式（密码框）下仍不抓：[paused] 为 true 时直接返回，
     * 不让密码出现在历史里。
     */
    fun refreshCurrent(context: Context) {
        if (paused) return
        val cm = manager ?: context.getSystemService(Context.CLIPBOARD_SERVICE)
            as? ClipboardManager ?: return
        // coerceToText(null) 对敏感 ClipData 依旧能拿到纯文本，只是不自动补 URI 权限
        readCurrent(cm, allowSensitive = true)?.let { add(it) }
    }

    private fun add(text: String) {
        if (text.length > 4000) return
        val existing = items.firstOrNull { it.text == text }
        // 重复复制同一内容：提到最前，保留原来的置顶状态
        items.removeAll { it.text == text }
        items.addFirst(ClipItem(text, System.currentTimeMillis(), existing?.pinned ?: false))
        trim()
        persist()
    }

    /** 超限时优先丢「未置顶」的最旧条目，置顶的一个都不动 */
    private fun trim() {
        while (items.size > MAX) {
            val victim = items.lastOrNull { !it.pinned } ?: return
            items.remove(victim)
        }
    }

    fun allItems(): List<ClipItem> = items.toList()

    /** 兼容旧调用：只要文本 */
    fun all(): List<String> = items.map { it.text }

    fun remove(text: String) {
        items.removeAll { it.text == text }
        persist()
    }

    fun togglePin(text: String) {
        val idx = items.indexOfFirst { it.text == text }
        if (idx < 0) return
        val item = items.elementAt(idx)
        items.removeAt(idx)
        val toggled = item.copy(pinned = !item.pinned)
        // 置顶的插到最前面（保持置顶区内按时间倒序）
        if (toggled.pinned) {
            val firstUnpinned = items.indexOfFirst { !it.pinned }
            if (firstUnpinned < 0) items.addLast(toggled) else items.add(firstUnpinned, toggled)
        } else {
            items.addFirst(toggled)
        }
        persist()
    }

    /** 清空时保留置顶条目 */
    fun clearUnpinned() {
        items.removeAll { !it.pinned }
        persist()
    }

    fun clear() {
        items.clear()
        persist()
    }
}
