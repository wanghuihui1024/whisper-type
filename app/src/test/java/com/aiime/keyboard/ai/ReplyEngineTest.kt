package com.aiime.keyboard.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 建议卡片的输出解析 + 屏幕上下文裁剪。
 * 模型返回的 JSON 经常带 Markdown 围栏、解释文字甚至直接给编号列表，
 * 解析器一旦只认「纯 JSON」，用户看到的就是空白卡片，所以这些脏输入都要覆盖。
 */
class ReplyEngineTest {

    // ---------- parse ----------

    @Test
    fun `标准 JSON 数组按条取出`() {
        val out = ReplyEngine.parse("""["好的","我看看","稍等我确认下"]""", 3)
        assertEquals(listOf("好的", "我看看", "稍等我确认下"), out)
    }

    @Test
    fun `带 Markdown 围栏的 JSON 也能解析`() {
        val raw = "```json\n[\"在路上了\",\"马上到\"]\n```"
        assertEquals(listOf("在路上了", "马上到"), ReplyEngine.parse(raw, 3))
    }

    @Test
    fun `JSON 前后混了解释文字时只取数组部分`() {
        val raw = "这是几个回复：[\"收到\",\"我处理下\"] 希望有帮助"
        assertEquals(listOf("收到", "我处理下"), ReplyEngine.parse(raw, 3))
    }

    @Test
    fun `条数超出请求数量时截断`() {
        val raw = """["一","二","三","四","五"]"""
        assertEquals(listOf("一", "二"), ReplyEngine.parse(raw, 2))
    }

    @Test
    fun `条目自带引号时去掉外层引号`() {
        val raw = """["“在开会”","'稍后回你'"]"""
        assertEquals(listOf("在开会", "稍后回你"), ReplyEngine.parse(raw, 3))
    }

    @Test
    fun `JSON 里的空字符串被过滤掉`() {
        val raw = """["好的","","   ","稍等"]"""
        assertEquals(listOf("好的", "稍等"), ReplyEngine.parse(raw, 4))
    }

    @Test
    fun `非 JSON 的编号列表退化为逐行取用`() {
        val raw = "1. 好的\n2. 稍等一下\n3. 我在忙"
        assertEquals(listOf("好的", "稍等一下", "我在忙"), ReplyEngine.parse(raw, 3))
    }

    @Test
    fun `列表符号被剥掉`() {
        val raw = "- 收到\n- 马上办\n• 稍后说"
        assertEquals(listOf("收到", "马上办", "稍后说"), ReplyEngine.parse(raw, 3))
    }

    @Test
    fun `完全无结构时整段截断成一条而不是返回空`() {
        val raw = "抱歉，我不太确定该怎么回复这句话，你可以自己想想。"
        val out = ReplyEngine.parse(raw, 3)
        assertEquals(1, out.size)
        assertTrue(out[0].isNotBlank())
        assertTrue(out[0].length <= 40)
    }

    @Test
    fun `超长单行不会当成一条建议塞进卡片`() {
        val raw = "啊".repeat(200)
        val out = ReplyEngine.parse(raw, 3)
        assertEquals(1, out.size)
        assertEquals(40, out[0].length)
    }

    // ---------- trimContext ----------

    @Test
    fun `空上下文不裁剪`() {
        val (kept, trimmed) = ReplyEngine.trimContext(emptyList())
        assertTrue(kept.isEmpty())
        assertFalse(trimmed)
    }

    @Test
    fun `行数未超预算时原样保留`() {
        val lines = (1..14).map { "第 $it 行" }
        val (kept, trimmed) = ReplyEngine.trimContext(lines)
        assertEquals(lines, kept)
        assertFalse(trimmed)
    }

    @Test
    fun `超出 14 行时只留最近的 14 行并标记已裁剪`() {
        val lines = (1..20).map { "第 $it 行" }
        val (kept, trimmed) = ReplyEngine.trimContext(lines)
        assertEquals(14, kept.size)
        assertEquals(lines.last(), kept.last())
        assertEquals(lines[6], kept.first())
        assertTrue(trimmed)
    }

    @Test
    fun `单行超 400 字截断并加省略提示`() {
        val long = "字".repeat(500)
        val (kept, trimmed) = ReplyEngine.trimContext(listOf(long))
        assertEquals(1, kept.size)
        assertTrue(kept[0].startsWith("字".repeat(400)))
        assertTrue(kept[0].endsWith("…（内容过长已省略）"))
        assertTrue(trimmed)
    }

    @Test
    fun `恰好 400 字的行不截断`() {
        val line = "字".repeat(400)
        val (kept, trimmed) = ReplyEngine.trimContext(listOf(line))
        assertEquals(line, kept[0])
        assertFalse(trimmed)
    }

    @Test
    fun `总字数超预算时从最旧的行开始丢`() {
        val lines = (1..14).map { "第${it}行".padEnd(200, '甲') }
        val (kept, trimmed) = ReplyEngine.trimContext(lines)
        assertTrue(trimmed)
        assertEquals(11, kept.size)
        assertEquals(lines[3], kept.first())
        assertEquals(lines.last(), kept.last())
        assertTrue(kept.sumOf { it.length } <= 2200)
    }

    @Test
    fun `裁剪永远优先保留最新一条`() {
        val lines = (1..14).map { "第${it}行".padEnd(200, '乙') }
        val (kept, _) = ReplyEngine.trimContext(lines)
        assertEquals(lines.last(), kept.last())
    }
}
