package com.aiime.keyboard.data

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/**
 * 剪贴板历史：进程内保留最近若干条文本。
 *
 * 只存内存不落盘，避免把用户复制的密码、验证码之类长期留在磁盘上。
 * 输入法作为前台应用时才能读到剪贴板，后台读会被系统拦。
 */
object ClipHistory {

    private const val MAX = 20

    private val items = ArrayDeque<String>()
    private var listener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var manager: ClipboardManager? = null

    /** 在输入法启动时挂一次监听，之后系统剪贴板变化会自动进历史 */
    fun attach(context: Context) {
        if (listener != null) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        manager = cm
        val l = ClipboardManager.OnPrimaryClipChangedListener {
            readCurrent(cm)?.let { add(it) }
        }
        cm.addPrimaryClipChangedListener(l)
        listener = l
        // 挂上时先抓一次当前内容
        readCurrent(cm)?.let { add(it) }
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
        val text = clip.getItemAt(0).coerceToText(null as Context?)?.toString()
        return text?.takeIf { it.isNotBlank() }
    }

    private fun add(text: String) {
        if (text.length > 4000) return
        items.remove(text)
        items.addFirst(text)
        while (items.size > MAX) items.removeLast()
    }

    fun all(): List<String> = items.toList()

    fun remove(text: String) {
        items.remove(text)
    }

    fun clear() = items.clear()
}
