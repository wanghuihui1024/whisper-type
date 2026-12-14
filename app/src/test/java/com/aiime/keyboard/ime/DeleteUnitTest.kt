package com.aiime.keyboard.ime

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 退格单位：按「字」而不是按「char」数。
 * 这些用例对应真机上踩过的坑：emoji 删一半、肤色组合删成半拉、家庭 emoji 删不干净。
 */
class DeleteUnitTest {

    @Test
    fun `普通汉字占一个单元`() {
        assertEquals(1, DeleteUnit.unitsBefore("你", 1))
        assertEquals(1, DeleteUnit.unitsBefore("你好", 1))
    }

    @Test
    fun `英文字母占一个单元`() {
        assertEquals(1, DeleteUnit.unitsBefore("abc", 1))
    }

    @Test
    fun `单个 emoji 占代理对两个单元`() {
        assertEquals(2, DeleteUnit.unitsBefore("😀", 1))
        assertEquals(2, DeleteUnit.unitsBefore("好😀", 1))
    }

    @Test
    fun `肤色组合整串一起删`() {
        // 👍🏽 = 主字符 + 肤色修饰符
        assertEquals(4, DeleteUnit.unitsBefore("👍🏽", 1))
    }

    @Test
    fun `变体选择符跟着主字符一起删`() {
        // ❤️ = U+2764 + U+FE0F
        assertEquals(2, DeleteUnit.unitsBefore("❤️", 1))
    }

    @Test
    fun `键帽组合符跟着一起删`() {
        // 1️⃣ = '1' + U+FE0F + U+20E3
        assertEquals(3, DeleteUnit.unitsBefore("1️⃣", 1))
    }

    @Test
    fun `家庭 emoji 的零宽连接串整串删`() {
        // 👨‍👩‍👧 = 人 + ZWJ + 人 + ZWJ + 人
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals(family.length, DeleteUnit.unitsBefore(family, 1))
    }

    @Test
    fun `取不到文本时返回 fallback`() {
        assertEquals(1, DeleteUnit.unitsBefore(null, 1))
        assertEquals(1, DeleteUnit.unitsBefore("", 1))
        assertEquals(2, DeleteUnit.unitsBefore(null, 2))
    }
}
