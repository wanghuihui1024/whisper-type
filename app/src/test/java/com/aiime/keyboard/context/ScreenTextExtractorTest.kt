package com.aiime.keyboard.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OCR 清洗是 AI 回复的上下文入口：噪声漏进去会直接带偏生成结果。
 * 这里只测 cleanOcrLines 的纯字符串逻辑，不碰无障碍 / Context。
 */
class ScreenTextExtractorTest {

    @Test
    fun `纯图标行被丢弃`() {
        assertEquals(
            emptyList<String>(),
            ScreenTextExtractor.cleanOcrLines(listOf("●●●", "+)", "···", "—"))
        )
    }

    @Test
    fun `表情发言保留`() {
        assertEquals(
            listOf("😂😂", "哈哈"),
            ScreenTextExtractor.cleanOcrLines(listOf("😂😂", "哈哈"))
        )
    }

    @Test
    fun `时间和日期噪声全部过滤`() {
        val raw = listOf(
            "10:41", "11:30:05", "周三18:30", "昨天 22:30", "前天",
            "2024-12-05 10:41", "12月5日 10:41", "11月30 日 10:41",
            "2024年12月5日 10:41", "67.2 MB", "0.51 KB/S", "+86 138 0013 8000"
        )
        assertEquals(emptyList<String>(), ScreenTextExtractor.cleanOcrLines(raw))
    }

    @Test
    fun `斜杠月日和全角时间戳也当噪声`() {
        val raw = listOf(
            "12/05", "12/05 10:41", "昨天22：30", "周三18：30", "１１：３０"
        )
        assertEquals(emptyList<String>(), ScreenTextExtractor.cleanOcrLines(raw))
    }

    @Test
    fun `带斜杠的正常发言不能误删`() {
        assertEquals(
            listOf("3/4 的人同意这个方案", "比分 3/4 很接近"),
            ScreenTextExtractor.cleanOcrLines(listOf("3/4 的人同意这个方案", "比分 3/4 很接近"))
        )
    }

    @Test
    fun `重复行只保留一次`() {
        assertEquals(
            listOf("你好", "世界"),
            ScreenTextExtractor.cleanOcrLines(listOf("你好", "世界", "你好", "世界"))
        )
    }

    @Test
    fun `草稿整行剔除忽略标点差异`() {
        val result = ScreenTextExtractor.cleanOcrLines(
            listOf("明天下午三点见", "明天下午三点见！", "收到"),
            draft = "明天下午三点见！"
        )
        assertEquals(listOf("收到"), result)
    }

    @Test
    fun `最多保留40行且总字数不超1400`() {
        val result = ScreenTextExtractor.cleanOcrLines((1..50).map { "消息$it" })
        assertEquals(40, result.size)
        assertEquals("消息11", result.first())
        assertEquals("消息50", result.last())

        val long = ScreenTextExtractor.cleanOcrLines((1..20).map { "行$it${"字".repeat(100)}" })
        assertTrue(long.sumOf { it.length } <= 1400)
    }
}
