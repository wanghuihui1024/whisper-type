package com.aiime.keyboard.ai

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * SSE 逐帧解码。
 * 这里覆盖的都是只在真机联网后才暴露的坑：中转站混进来的注释行、坏 JSON、
 * 以及「答案：」被拆在两帧里的情况——没有这层测试就只能靠肉眼盯着聊天框猜。
 *
 * 帧体统一用 JSONObject 拼，避免手写转义把换行写坏成非法 JSON。
 */
class StreamReaderTest {

    /** 固定用 LF：服务端 SSE 里的换行就是 \n，不能跟着 Windows 的 CRLF 走 */
    private val nl = 10.toChar().toString()

    private fun frame(delta: JSONObject): String {
        val choices = JSONArray().put(JSONObject().put("delta", delta))
        return "data: " + JSONObject().put("choices", choices).toString()
    }

    private fun contentFrame(text: String) = frame(JSONObject().put("content", text))

    private fun reasoningFrame(text: String, key: String = "reasoning_content") =
        frame(JSONObject().put(key, text))

    @Test
    fun `正文增量逐帧累积`() {
        val reader = StreamReader(inlineThink = false)
        assertEquals(SseStep.DELTA, reader.feed(contentFrame("你")))
        assertEquals("你", reader.content())
        assertEquals(SseStep.DELTA, reader.feed(contentFrame("好啊")))
        assertEquals("你好啊", reader.content())
        assertEquals("你好啊", reader.answer())
        assertEquals("", reader.thinking())
    }

    @Test
    fun `DONE 帧结束且不产生内容`() {
        val reader = StreamReader(inlineThink = false)
        reader.feed(contentFrame("好"))
        assertEquals(SseStep.DONE, reader.feed("data: [DONE]"))
        assertEquals("好", reader.answer())
    }

    @Test
    fun `reasoning_content 累积到思考区`() {
        val reader = StreamReader(inlineThink = false)
        assertEquals(SseStep.DELTA, reader.feed(reasoningFrame("先想一下")))
        reader.feed(reasoningFrame("再说"))
        assertEquals("先想一下再说", reader.thinking())
        assertEquals("", reader.content())
    }

    @Test
    fun `中转站用 reasoning 别名时同样进思考区`() {
        val reader = StreamReader(inlineThink = false)
        assertEquals(SseStep.DELTA, reader.feed(reasoningFrame("思路", key = "reasoning")))
        assertEquals("思路", reader.thinking())
    }

    @Test
    fun `非 data 行 空 delta 坏 JSON 全部跳过`() {
        val reader = StreamReader(inlineThink = false)
        assertEquals(SseStep.SKIP, reader.feed(": keep-alive"))
        assertEquals(SseStep.SKIP, reader.feed("event: message"))
        assertEquals(SseStep.SKIP, reader.feed(""))
        assertEquals(SseStep.SKIP, reader.feed("data: {坏掉的"))
        assertEquals(SseStep.SKIP, reader.feed("""data: {"choices":[]}"""))
        assertEquals(SseStep.SKIP, reader.feed("""data: {"choices":[{"delta":{}}]}"""))
        assertEquals("", reader.answer())
    }

    @Test
    fun `坏帧之后的正常帧仍然能出内容`() {
        val reader = StreamReader(inlineThink = false)
        reader.feed("data: {坏掉的")
        assertEquals(SseStep.DELTA, reader.feed(contentFrame("还在")))
        assertEquals("还在", reader.answer())
    }

    @Test
    fun `先想后答在同一帧内切开思考与正文`() {
        val reader = StreamReader(inlineThink = true)
        assertEquals(
            SseStep.DELTA,
            reader.feed(contentFrame("思考：先确认对方在不在。" + nl + "答案：明天下午三点"))
        )
        assertEquals("先确认对方在不在。", reader.thinking())
        assertEquals("明天下午三点", reader.content())
        assertEquals("明天下午三点", reader.answer())
    }

    @Test
    fun `答案分隔符被拆到两帧时只在拼好后切分`() {
        val reader = StreamReader(inlineThink = true)
        reader.feed(contentFrame("思考：先问下时间" + nl + "答案"))
        // 分隔符还不完整，此时整段都算正文，只是前缀被剥掉
        assertEquals("先问下时间" + nl + "答案", reader.content())

        assertEquals(SseStep.DELTA, reader.feed(contentFrame("：可以")))
        assertEquals("先问下时间", reader.thinking())
        assertEquals("可以", reader.content())
    }

    @Test
    fun `模型没给答案标记时整段当正文并去掉残留前缀`() {
        val reader = StreamReader(inlineThink = true)
        reader.feed(contentFrame("思考：这条不好接话"))
        assertEquals("", reader.thinking())
        assertEquals("这条不好接话", reader.content())
    }

    @Test
    fun `服务端发来的转义换行能正常解析`() {
        // 真实 SSE 里的换行是 JSON 转义（反斜杠 + n），不是裸换行；
        // 用字符码拼出来，避免测试源码自己先把转义吃掉。
        val backslash = 92.toChar().toString()
        val escaped = "第一行" + backslash + "n第二行"
        val reader = StreamReader(inlineThink = false)
        assertEquals(
            SseStep.DELTA,
            reader.feed("""data: {"choices":[{"delta":{"content":"$escaped"}}]}""")
        )
        assertEquals("第一行" + nl + "第二行", reader.content())
    }

    @Test
    fun `answer 去掉首尾空白，避免卡片里出现空行`() {
        val reader = StreamReader(inlineThink = false)
        reader.feed(contentFrame("  好的  "))
        assertEquals("  好的  ", reader.content())
        assertEquals("好的", reader.answer())
    }
}
