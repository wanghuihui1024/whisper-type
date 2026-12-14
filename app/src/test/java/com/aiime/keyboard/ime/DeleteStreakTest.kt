package com.aiime.keyboard.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「长按 ⌫ 可清空」提示的判定：连删够快够多才提示，且只提示一次。 */
class DeleteStreakTest {

    @Test
    fun `删到第六下才提示`() {
        val s = DeleteStreak()
        repeat(5) { i -> assertFalse("第 ${i + 1} 下不该提示", s.tick(1000L, true)) }
        assertTrue(s.tick(1000L, true))
    }

    @Test
    fun `只提示一次`() {
        val s = DeleteStreak()
        repeat(6) { s.tick(1000L, true) }
        assertFalse(s.tick(1000L, true))
        assertFalse(s.tick(1000L, true))
    }

    @Test
    fun `中间停了超过 1_5 秒 计数重来`() {
        val s = DeleteStreak()
        repeat(4) { s.tick(1000L, true) }
        assertEquals(4, s.current)
        // 1600ms 之后再来，这一串从 1 开始
        assertFalse(s.tick(2600L, true))
        assertEquals(1, s.current)
        repeat(4) { i -> assertFalse("第 ${i + 2} 下不该提示", s.tick(2600L, true)) }
        assertTrue(s.tick(2600L, true))
    }

    @Test
    fun `刚好 1_5 秒不算断开`() {
        val s = DeleteStreak()
        repeat(5) { s.tick(1000L, true) }
        assertTrue(s.tick(2500L, true))
    }

    @Test
    fun `没资格提示时先攒着 一有资格就提示`() {
        val s = DeleteStreak()
        repeat(6) { s.tick(1000L, false) }
        // 键盘重新可见：已经删够 6 下，这一下就该提示，而不是把机会烧掉
        assertTrue(s.tick(2000L, true))
    }

    @Test
    fun `reset 后重新开始`() {
        val s = DeleteStreak()
        repeat(6) { s.tick(1000L, true) }
        s.reset()
        assertEquals(0, s.current)
        repeat(5) { assertFalse(s.tick(3000L, true)) }
        assertTrue(s.tick(3000L, true))
    }
}
