package com.aiime.keyboard.ime

/**
 * 「长按 ⌫ 可清空」提示的判定：连着删够快、够多才提醒一次。
 *
 * 原来这段是 `AiImeService` 里的三个可变字段（计数、上次时间、是否正在显示），
 * 阈值 6 和时间窗 1500ms 埋在 if 里，想调只有装机试。抽出来之后规则可测，
 * 也顺手修掉一个旧毛病：以前键盘不可见时也会把「已提示过」写进偏好，
 * 等于用户白白错过唯一一次提示——现在由调用方把「能不能提示」传进来，
 * 没资格提示时就不消耗这次机会。
 */
class DeleteStreak(
    private val windowMs: Long = 1_500,
    private val threshold: Int = 6
) {

    private var count = 0
    private var lastAt = 0L
    private var fired = false

    /** 当前这一串连续删除的次数，供调试/测试观察 */
    val current: Int get() = count

    /**
     * 记一次删除。
     *
     * @param now 本次删除的时间戳（毫秒）
     * @param canHint 这一次有没有资格提示（键盘可见、且从没提示过）
     * @return true 表示该弹提示了，同一个实例只会返回一次
     */
    fun tick(now: Long, canHint: Boolean): Boolean {
        if (now - lastAt > windowMs) count = 0
        count++
        lastAt = now
        if (fired || !canHint || count < threshold) return false
        fired = true
        return true
    }

    /** 退出输入框、会话重开时重置 */
    fun reset() {
        count = 0
        lastAt = 0L
        fired = false
    }
}
