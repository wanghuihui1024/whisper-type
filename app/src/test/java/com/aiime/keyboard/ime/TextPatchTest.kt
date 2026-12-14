package com.aiime.keyboard.ime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextPatchTest {

    @Test
    fun 原文紧贴光标才允许替换() {
        assertTrue(TextPatch.tailMatches("今天天气不错", 6, "天气不错"))
    }

    @Test
    fun 用户改过原文就放弃() {
        // 原文还在，但已经被改成了别的字
        assertFalse(TextPatch.tailMatches("今天天气真好", 6, "天气不错"))
    }

    @Test
    fun 原文不在末尾也放弃() {
        // 原文存在于中间，但光标后面还有字——不能被整段覆盖
        assertFalse(TextPatch.tailMatches("天气不错啊", 6, "天气不错"))
    }

    @Test
    fun 空原文不替换() {
        assertFalse(TextPatch.tailMatches("随便什么", 4, ""))
    }

    @Test
    fun 光标越界不替换() {
        assertFalse(TextPatch.tailMatches("短", 10, "短"))
    }

    @Test
    fun 原文比光标长不替换() {
        assertFalse(TextPatch.tailMatches("好", 1, "很好"))
    }

    @Test
    fun 空输入框不替换() {
        assertFalse(TextPatch.tailMatches("", 0, "任何"))
    }
}
