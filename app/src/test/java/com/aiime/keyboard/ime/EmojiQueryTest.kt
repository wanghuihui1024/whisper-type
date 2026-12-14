package com.aiime.keyboard.ime

import org.junit.Assert.assertEquals
import org.junit.Test

/** 表情搜索框的输入规则：只收字母数字、上限 20、退格删一个。 */
class EmojiQueryTest {

    @Test
    fun `追加字母数字`() {
        assertEquals("xiao", EmojiQuery.append("xia", "o"))
        assertEquals("abc123", EmojiQuery.append("abc", "123"))
    }

    @Test
    fun `过滤标点和空格`() {
        assertEquals("ab", EmojiQuery.append("a", " b!."))
        assertEquals("a", EmojiQuery.append("a", "，。 "))
    }

    @Test
    fun `汉字保留 可直接搜中文别名`() {
        assertEquals("笑", EmojiQuery.append("", "笑"))
        assertEquals("思考", EmojiQuery.append("思", "考"))
    }

    @Test
    fun `超过上限不再追加`() {
        val full = "a".repeat(EmojiQuery.MAX_LENGTH)
        assertEquals(full, EmojiQuery.append(full, "b"))
    }

    @Test
    fun `一次追加就超长时截到上限`() {
        val got = EmojiQuery.append("a".repeat(18), "bcdef")
        assertEquals(EmojiQuery.MAX_LENGTH, got.length)
    }

    @Test
    fun `退格删最后一个字符`() {
        assertEquals("xia", EmojiQuery.dropLast("xiao"))
        assertEquals("", EmojiQuery.dropLast("x"))
    }

    @Test
    fun `空串退格保持为空`() {
        assertEquals("", EmojiQuery.dropLast(""))
    }
}
