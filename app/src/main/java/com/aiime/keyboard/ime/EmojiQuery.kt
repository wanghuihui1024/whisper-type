package com.aiime.keyboard.ime

/**
 * 表情搜索框的输入规则：只收文字与数字（字母、数字、汉字都算），标点/空格滤掉，最多 20 个字符。
 *
 * 汉字特意保留：词库里每条都带中文别名（「笑」「思考」），中文用户直接输入中文关键词更顺手。
 *
 * 单独抽出来是因为这段规则在「按键打进来」和「退格删掉」两条路上都要用，
 * 且全是纯判断，适合单测；顺带把上限和过滤规则固定下来，免得两处各写一份走偏。
 */
object EmojiQuery {

    /** 搜索词上限：再长也匹配不到，反而把编码行挤满 */
    const val MAX_LENGTH = 20

    /** 追加一个输入：过滤掉标点/空格，超长直接忽略 */
    fun append(current: String, raw: String): String {
        val filtered = raw.filter { it.isLetterOrDigit() }
        if (filtered.isEmpty()) return current
        if (current.length >= MAX_LENGTH) return current
        return (current + filtered).take(MAX_LENGTH)
    }

    /** 退格：删掉最后一个字符，空串原样返回 */
    fun dropLast(current: String): String = if (current.isEmpty()) current else current.dropLast(1)
}
