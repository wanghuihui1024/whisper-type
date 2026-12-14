package com.aiime.keyboard.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 九键编码反推拼音：数字码是硬约束，不匹配宁可返回 null。 */
class PinyinGuessTest {

    @Test
    fun `字母转九键数字`() {
        assertEquals("64426", PinyinGuess.digitsOf("nihao"))
        assertEquals("64426", PinyinGuess.digitsOf("ni hao"))
        assertEquals("9264", PinyinGuess.digitsOf("yang"))
    }

    @Test
    fun `单音字按读音表反推`() {
        val readings = mapOf('你' to listOf("ni"), '好' to listOf("hao"))
        assertEquals("ni hao", PinyinGuess.guessWithReadings(readings, "你好", "64426"))
    }

    @Test
    fun `多音字按数字码挑出正确读音`() {
        val readings = mapOf('太' to listOf("tai", "tui"), '阳' to listOf("yang"))
        // tui=884 匹配，tai=824 不匹配；必须跳过第一个读音
        assertEquals("tui yang", PinyinGuess.guessWithReadings(readings, "太阳", "8849264"))
        assertNull(PinyinGuess.guessWithReadings(readings, "太阳", "9999999"))
    }

    @Test
    fun `未知字或空输入返回空`() {
        val readings = mapOf('你' to listOf("ni"))
        assertNull(PinyinGuess.guessWithReadings(readings, "好", "64426"))
        assertNull(PinyinGuess.guessWithReadings(readings, "", "64426"))
        assertNull(PinyinGuess.guessWithReadings(readings, "你", ""))
    }

    @Test
    fun `编码不吻合不显示错误拼音`() {
        val readings = mapOf('你' to listOf("ni"), '好' to listOf("hao"))
        assertNull(PinyinGuess.guessWithReadings(readings, "你好", "6426"))
    }
}
