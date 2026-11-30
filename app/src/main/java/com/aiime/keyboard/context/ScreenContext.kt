package com.aiime.keyboard.context

data class ScreenContext(
    val packageName: String,
    val appLabel: String,
    /** 按屏幕顺序排列的可见文字，最后一条通常最新 */
    val lines: List<String>,
    /** 输入框里已有的草稿 */
    val draft: String = "",
    val isChat: Boolean = false,
    val capturedAt: Long = System.currentTimeMillis()
) {
    val lastLine: String get() = lines.lastOrNull().orEmpty()
    val signature: String get() = "$packageName|${lines.size}|$lastLine"
}

object ScreenContextStore {

    @Volatile
    var current: ScreenContext? = null
        private set

    var listener: ((ScreenContext?) -> Unit)? = null

    fun update(ctx: ScreenContext?) {
        current = ctx
        listener?.invoke(ctx)
    }

    fun clear() = update(null)
}
