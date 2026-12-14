package com.aiime.keyboard.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 联想学习状态机。规则都是真机用出来的，改之前先确认这里每一条是不是真的想改。
 */
class CommitLearnerTest {

    @Test
    fun `第一次上屏没有前文 不产生学习`() {
        val l = CommitLearner()
        assertNull(l.onCommit("好", true))
        assertEquals("好", l.previous)
    }

    @Test
    fun `两个词接连上屏 学出前一词语`() {
        val l = CommitLearner()
        l.onCommit("今天", true)
        val learn = l.onCommit("天气", true)
        assertEquals("今天", learn?.prev)
        assertEquals("天气", learn?.next)
    }

    @Test
    fun `中间夹标点 不学标点 但前文保留`() {
        val l = CommitLearner()
        l.onCommit("好", true)
        assertNull(l.onCommit("，", true))
        val learn = l.onCommit("的", true)
        assertEquals("好", learn?.prev)
        assertEquals("的", learn?.next)
    }

    @Test
    fun `敲过空格 学到的词带前导空格`() {
        val l = CommitLearner()
        l.onCommit("今天", true)
        assertNull(l.onCommit(" ", true))
        val learn = l.onCommit("天气", true)
        assertEquals(" 天气", learn?.next)
    }

    @Test
    fun `同一个词连着上屏 不学`() {
        val l = CommitLearner()
        l.onCommit("好", true)
        assertNull(l.onCommit("好", true))
        assertEquals("好", l.previous)
    }

    @Test
    fun `英文模式上屏清空前文`() {
        val l = CommitLearner()
        l.onCommit("好", true)
        assertNull(l.onCommit("hello", false))
        assertNull(l.previous)
    }

    @Test
    fun `英文词不进学习`() {
        val l = CommitLearner()
        l.onCommit("好", true)
        assertNull(l.onCommit("hello", true))
        // 前文没被英文覆盖，后面还能接着学
        assertEquals("好", l.previous)
    }

    @Test
    fun `超过八个字的长句不学`() {
        val l = CommitLearner()
        l.onCommit("好", true)
        assertNull(l.onCommit("一二三四五六七八九", true))
        assertEquals("好", l.previous)
    }

    @Test
    fun `空上屏不学 也不清前文`() {
        val l = CommitLearner()
        l.onCommit("好", true)
        assertNull(l.onCommit("", true))
        assertEquals("好", l.previous)
    }

    @Test
    fun `reset 后忘掉前文`() {
        val l = CommitLearner()
        l.onCommit("好", true)
        l.reset()
        assertNull(l.previous)
        assertNull(l.onCommit("的", true))
    }

    @Test
    fun `可学词判定`() {
        assertTrue(CommitLearner.isLearnableWord("好"))
        assertTrue(CommitLearner.isLearnableWord("今天天气"))
        assertTrue(!CommitLearner.isLearnableWord(""))
        assertTrue(!CommitLearner.isLearnableWord("abc"))
        assertTrue(!CommitLearner.isLearnableWord("你好，"))
        assertTrue(!CommitLearner.isLearnableWord("一二三四五六七八九"))
    }
}
