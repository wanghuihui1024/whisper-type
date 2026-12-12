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

    /**
     * 最近一次「扫了但一个字都没拿到」的应用名。
     *
     * 微信 8.0.52 起对第三方无障碍服务隐藏节点树：root 有包名、子节点全空，
     * 这不是权限没开，也不是还没扫到。状态栏必须能把这个和「正在等」区分开，
     * 否则会一直停在「读聊天内容后自动生成回复」这种假承诺上。
     */
    @Volatile
    var lastEmptyLabel: String? = null
        private set

    @Volatile
    var lastEmptyPackage: String? = null
        private set

    /**
     * 键盘顶端在屏幕上的 y 坐标，由输入法弹出时写入。
     * 截图 OCR 只认这条线以上的内容 —— 键盘、候选栏、各类面板自己的字都不是聊天内容。
     */
    @Volatile
    var keyboardTopY: Int = 0

    /** 输入框里已有的文字，由输入法在弹出/选区变化时写入，供 OCR 剔掉「自己要说的话」 */
    @Volatile
    var draftHint: String = ""

    /**
     * 系统没给这个无障碍服务截图能力。
     *
     * 能力来自 accessibility_service_config 的 canTakeScreenshot，只在服务绑定时读一次：
     * 应用更新后系统不会自动重读，得让用户把无障碍开关关一次再开。
     * 这个标记就是为了把「需要重新开一次权限」说出口，而不是让 OCR 静默失败。
     */
    @Volatile
    var screenshotBlocked: Boolean = false

    var listener: ((ScreenContext?) -> Unit)? = null

    /** 只用来刷新状态栏文案，不触发自动生成（避免拿上一条旧上下文去请求） */
    var statusListener: (() -> Unit)? = null

    fun update(ctx: ScreenContext?) {
        if (ctx != null) {
            lastEmptyLabel = null
            lastEmptyPackage = null
        }
        current = ctx
        listener?.invoke(ctx)
    }

    fun noteEmpty(pkg: String, label: String) {
        // 换了应用又读不到内容：上一条别的应用的文字已经没有意义，清掉，
        // 否则状态栏会拿着 QQ 的最后一句冒充微信的内容。
        val stale = current != null && current?.packageName != pkg
        if (stale) {
            current = null
            listener?.invoke(null)
        }
        if (lastEmptyPackage == pkg && lastEmptyLabel == label) {
            statusListener?.invoke()
            return
        }
        lastEmptyPackage = pkg
        lastEmptyLabel = label
        statusListener?.invoke()
    }

    fun clear() {
        current = null
        lastEmptyLabel = null
        lastEmptyPackage = null
        listener?.invoke(null)
    }
}
