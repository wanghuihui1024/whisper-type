package com.aiime.keyboard.ime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.inputmethod.InputConnection
import com.aiime.keyboard.Diag
import com.aiime.keyboard.R

/**
 * 对宿主输入框的几样「安全操作」：全选、复制、粘贴、整段替换。
 *
 * 这些动作在输入法里比看起来麻烦：
 * - 选区是宿主 App 维护的，`getSelectedText` 在不少实现里直接返回 null，
 *   所以能交给 App 自己做就先交给它（[InputConnection.performContextMenuAction]）；
 * - 整段替换必须先确认原文还在原处，用户改过一个字就不能动，
 *   否则「AI 改写」会把用户新打的字一起吃掉（[TextPatch.tailMatches]）；
 * - 粘贴读的是系统剪贴板，读不到要给提示，不能静默什么都不发生。
 */
class TextOps(private val host: Host) {

    interface Host {
        fun connection(): InputConnection?
        fun context(): Context
        fun string(id: Int): String
        fun toast(text: String)
    }

    fun selectAll() {
        val ic = host.connection() ?: return
        // 先试 App 自带的全选，不支持就自己设选区
        val handled = runCatching {
            ic.performContextMenuAction(android.R.id.selectAll)
        }.getOrDefault(false)
        if (handled) return
        runCatching {
            val et = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) ?: return
            val len = et.text?.length ?: 0
            if (len > 0) ic.setSelection(0, len)
        }.onFailure { Diag.e("selectAll failed", it) }
    }

    fun copy() {
        val ic = host.connection() ?: return
        // 优先交给 App 自己复制：选区是 App 侧维护的，
        // 输入法 getSelectedText 在不少实现里拿不到（返回 null）
        val handled = runCatching {
            ic.performContextMenuAction(android.R.id.copy)
        }.getOrDefault(false)
        if (handled) {
            host.toast(host.string(R.string.tools_copied))
            return
        }
        val sel = runCatching { ic.getSelectedText(0)?.toString() }.getOrNull()
            ?: runCatching {
                val et = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
                    ?: return@runCatching null
                val st = et.selectionStart
                val en = et.selectionEnd
                val text = et.text?.toString()
                if (text != null && st in 0 until en && en <= text.length) {
                    text.substring(st, en)
                } else null
            }.getOrNull()
        if (sel.isNullOrEmpty()) {
            host.toast(host.string(R.string.tools_no_selection))
            return
        }
        clipboard().setPrimaryClip(ClipData.newPlainText("aiime", sel))
        host.toast(host.string(R.string.tools_copied))
    }

    fun paste() {
        val ic = host.connection() ?: return
        val clip = clipboard().primaryClip
        val text = if (clip == null || clip.itemCount == 0) null else {
            clip.getItemAt(0).coerceToText(host.context())?.toString()
        }
        if (text.isNullOrEmpty()) {
            host.toast(host.string(R.string.tools_empty_clip))
            return
        }
        ic.commitText(text, 1)
    }

    /**
     * 若输入框末尾仍是 [original]，把它整段换成 [replacement]。
     * 用户已经动过那段文字就放弃，返回 false 交给调用方决定怎么处理。
     */
    fun replaceIfIntact(original: String, replacement: String): Boolean {
        val ic = host.connection() ?: return false
        val et = runCatching {
            ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull() ?: return false
        val full = et.text?.toString().orEmpty()
        if (!TextPatch.tailMatches(full, et.selectionEnd, original)) return false
        return runCatching {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(original.length, 0)
            ic.commitText(replacement, 1)
            ic.endBatchEdit()
            true
        }.getOrDefault(false)
    }

    private fun clipboard(): ClipboardManager =
        host.context().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
}

/**
 * 「原文是否还紧贴光标」的判定。抽成纯函数，因为这是 AI 改写最容易出事的地方：
 * 判断错一次，用户刚打的字就被整段覆盖。
 */
object TextPatch {

    /**
     * @param full 输入框全文
     * @param cursor 光标位置
     * @param original 上次写进去的原文
     */
    fun tailMatches(full: String, cursor: Int, original: String): Boolean {
        if (original.isEmpty()) return false
        // 有些 App 不提供选区信息（返回 -1），这时不能猜，直接放弃
        if (cursor < original.length || full.length < cursor) return false
        return full.substring(cursor - original.length, cursor) == original
    }
}
