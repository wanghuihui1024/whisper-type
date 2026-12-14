package com.aiime.keyboard.ime

import org.junit.Assert.assertEquals
import org.junit.Test

/** 引导气泡的摆位：居中、贴边夹回、三角跟随。 */
class HintGeometryTest {

    private fun place(
        hostWidth: Int = 1000,
        anchorCenter: Int = 500,
        bubbleWidth: Int = 200,
        rowBottom: Int = 900,
        margin: Int = 8,
        caretWidth: Int = 10,
        gap: Int = 2
    ) = HintGeometry.place(hostWidth, anchorCenter, bubbleWidth, rowBottom, margin, caretWidth, gap)

    @Test
    fun `按钮在中间 气泡居中 三角零偏移`() {
        val p = place()
        assertEquals(400, p.bubbleX)
        assertEquals(0, p.caretX)
        assertEquals(902, p.bubbleY)
    }

    @Test
    fun `按钮靠左 气泡夹在左边距 三角右移`() {
        val p = place(anchorCenter = 100)
        assertEquals(8, p.bubbleX)
        // 按钮中心 100 相对气泡中心 108，三角左移 8
        assertEquals(-8, p.caretX)
    }

    @Test
    fun `按钮靠右 气泡夹在右边距 三角左移`() {
        val p = place(anchorCenter = 950)
        // maxX = 1000 - 200 - 8 = 792
        assertEquals(792, p.bubbleX)
        // 按钮中心 950，气泡中心 892，三角右移 58
        assertEquals(58, p.caretX)
    }

    @Test
    fun `宽度还没量出来时 气泡贴左边不越界`() {
        val p = place(hostWidth = 0)
        assertEquals(8, p.bubbleX)
        // 三角仍指着按钮中心 500：500 - (8 + 95) - 5 = 392
        assertEquals(392, p.caretX)
    }

    @Test
    fun `气泡比屏幕还宽时 左边距优先`() {
        val p = place(bubbleWidth = 1200)
        assertEquals(8, p.bubbleX)
    }

    @Test
    fun `gap 决定气泡离按钮行多远`() {
        assertEquals(906, place(gap = 6).bubbleY)
        assertEquals(900, place(gap = 0).bubbleY)
    }
}
