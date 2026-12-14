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
        val l = ClipboardManager.OnPrimaryClipChangedListener {
            if (paused) return@OnPrimaryClipChangedListener
            readCurrent(cm)?.let { add(it) }
        }
        cm.addPrimaryClipChangedListener(l)
        listener = l
        // 挂上时先抓一次当前内容（安全模式下不抓）
        if (!paused) readCurrent(cm)?.let { add(it) }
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

    private fun readCurrent(cm: ClipboardManager): String? {
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        // 系统标记为敏感的剪贴板（密码、验证码）不进历史
        if (isSensitive(clip)) return null
        val text = clip.getItemAt(0).coerceToText(null as Context?)?.toString()
        return text?.takeIf { it.isNotBlank() }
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

    private fun add(text: String) {
        if (text.length > 4000) return
        val existing = items.firstOrNull { it.text == text }
        // 重复复制同一内容：提到最前，保留原来的置顶状态
        items.removeAll { it.text == text }
        items.addFirst(ClipItem(text, System.currentTimeMillis(), existing?.pinned ?: false))
        trim()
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
    }

    /** 清空时保留置顶条目 */
    fun clearUnpinned() {
        items.removeAll { !it.pinned }
    }

    fun clear() = items.clear()
}
