package com.aiime.keyboard.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartComposeTest {

    private class FakeHost : SmartCompose.Host {
        var enabledFlag = true
        var context = ""
        var clock = 100_000L
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        val requests = mutableListOf<String>()
        var pending: ((String?) -> Unit)? = null
        val changes = mutableListOf<String?>()
        var interval = SmartCompose.MIN_INTERVAL_MS

        override fun enabled(): Boolean = enabledFlag
        override fun contextBefore(): String = context
        override fun minIntervalMs(): Long = interval
        override fun request(context: String, done: (String?) -> Unit) {
            requests += context
            pending = done
        }

        override fun onChanged(text: String?) {
            changes += text
        }

        override fun schedule(delayMs: Long, task: () -> Unit) {
            scheduled += delayMs to task
        }

        override fun cancelScheduled() {
            scheduled.clear()
        }

        fun runScheduled() {
            scheduled.last().second()
        }
    }

    private fun holder(host: FakeHost) = SmartCompose(host) { host.clock }

    @Test
    fun 没有前文不请求() {
        val host = FakeHost().apply { context = "好" }
        val c = holder(host)

        c.onTyping("ni")
        assertTrue(host.scheduled.isEmpty())
        assertTrue(host.requests.isEmpty())
    }

    @Test
    fun 没在组合态不请求() {
        val host = FakeHost().apply { context = "今天天气不错，" }
        val c = holder(host)

        c.onTyping("")
        assertTrue(host.scheduled.isEmpty())
        assertTrue(host.requests.isEmpty())
    }

    @Test
    fun 开关关闭不请求() {
        val host = FakeHost().apply {
            context = "今天天气不错，"
            enabledFlag = false
        }
        val c = holder(host)

        c.onTyping("wo")
        assertTrue(host.scheduled.isEmpty())
    }

    @Test
    fun 停顿后请求并展示结果() {
        val host = FakeHost().apply { context = "今天天气不错，" }
        val c = holder(host)

        c.onTyping("wo")
        assertEquals(1, host.scheduled.size)
        assertEquals(SmartCompose.DEBOUNCE_MS, host.scheduled[0].first)

        host.runScheduled()
        assertEquals(listOf("今天天气不错，"), host.requests)

        host.pending?.invoke("我们出去走走吧")
        assertEquals("我们出去走走吧", c.suggestion)
        // 第一次 null 是「已排上队、先亮占位」，第二次才是结果
        assertEquals(listOf(null, "我们出去走走吧"), host.changes)
    }

    @Test
    fun 等待期间挂占位结果回来就撤掉() {
        val host = FakeHost().apply { context = "今天天气不错，" }
        val c = holder(host)

        c.onTyping("wo")
        assertTrue(c.pending)
        assertNull(c.suggestion)
        assertEquals(null, host.changes.last())

        host.runScheduled()
        host.pending?.invoke("我们出去玩吧")
        assertTrue(!c.pending)
        assertEquals("我们出去玩吧", c.suggestion)
    }

    @Test
    fun 没有前文不挂占位() {
        val host = FakeHost().apply { context = "" }
        val c = holder(host)

        c.onTyping("ni")
        assertTrue(!c.pending)
        assertTrue(host.changes.isEmpty())
    }

    @Test
    fun 清空时连占位一起撤掉() {
        val host = FakeHost().apply { context = "今天天气不错，" }
        val c = holder(host)

        c.onTyping("wo")
        assertTrue(c.pending)

        c.clear()
        assertTrue(!c.pending)
        assertNull(c.suggestion)
        assertEquals(listOf(null, null), host.changes)
        assertTrue(host.scheduled.isEmpty())
    }

    @Test
    fun 组合串超长清掉建议且不再问() {
        val host = FakeHost().apply { context = "今天天气不错，" }
        val c = holder(host)
        c.onTyping("wo")
        host.runScheduled()
        host.pending?.invoke("我们出去玩吧")
        assertEquals("我们出去玩吧", c.suggestion)

        c.onTyping("womenschuqule")
        assertNull(c.suggestion)
        assertTrue(host.scheduled.isEmpty())
    }

    @Test
    fun 组合串一变旧建议立刻撤掉() {
        val host = FakeHost().apply { context = "今天天气不错，" }
        val c = holder(host)
        c.onTyping("wo")
        host.runScheduled()
        host.pending?.invoke("我们出去玩吧")

        c.onTyping("wom")
        assertNull(c.suggestion)
        // 最后一次 onChanged 是 null
        assertEquals(null, host.changes.last())
        // 而且新的一轮已经排上
        assertEquals(1, host.scheduled.size)
    }

    @Test
    fun 两次请求之间按最小间隔退避() {
        val host = FakeHost().apply { context = "今天天气不错，" }
        val c = holder(host)

        c.onTyping("wo")
        host.runScheduled()
        host.pending?.invoke("我们出去玩吧")

        // 立刻再打一个字：距上次请求不到 4 秒，应该把剩余时间等够
        host.clock += 1_000
        c.onTyping("wom")
        val delay = host.scheduled.last().first
        assertEquals(SmartCompose.MIN_INTERVAL_MS - 1_000 + SmartCompose.DEBOUNCE_MS, delay)
    }

    @Test
    fun 请求失败时挂通道忙而不是静默消失() {
        val host = FakeHost().apply { context = "今天天气不错，" }
        val c = holder(host)

        c.onTyping("wo")
        host.runScheduled()
        // 限流/断网：模型那边什么都没回来
        host.pending?.invoke(null)

        assertTrue(!c.pending)
        assertTrue(c.busy)
        assertNull(c.suggestion)
        // 5 秒后自己收掉
        assertEquals(SmartCompose.BUSY_MS, host.scheduled.last().first)
        host.runScheduled()
        assertTrue(!c.busy)
    }

    @Test
    fun 再打字立刻收起通道忙() {
        val host = FakeHost().apply { context = "今天天气不错，" }
        val c = holder(host)

        c.onTyping("wo")
        host.runScheduled()
        host.pending?.invoke(null)
        assertTrue(c.busy)

        host.clock += 5_000
        c.onTyping("wom")
        assertTrue(!c.busy)
    }

    @Test
    fun 间隔跟着通道走() {
        // 试用通道 45 秒一次：退避时间要按它算，不能拿 4 秒去撞限流
        val host = FakeHost().apply {
            context = "今天天气不错，"
            interval = 45_000
        }
        val c = holder(host)

        c.onTyping("wo")
        host.runScheduled()
        host.pending?.invoke("我们出去玩吧")

        host.clock += 1_000
        c.onTyping("wom")
        assertEquals(45_000 - 1_000 + SmartCompose.DEBOUNCE_MS, host.scheduled.last().first)
    }

    @Test
    fun 过期的结果直接丢掉() {
        val host = FakeHost().apply { context = "今天天气不错，" }
        val c = holder(host)

        c.onTyping("wo")
        host.runScheduled()
        val stale = host.pending!!

        // 请求还没回来，用户又打了一个字：新一轮把序号推进
        host.clock += 5_000
        c.onTyping("wom")

        stale("过期的上一条")
        assertNull(c.suggestion)
        assertTrue(host.changes.none { it == "过期的上一条" })
    }

    @Test
    fun 点补全会取走文本并清空() {
        val host = FakeHost().apply { context = "今天天气不错，" }
        val c = holder(host)
        c.onTyping("wo")
        host.runScheduled()
        host.pending?.invoke("我们出去玩吧")

        assertEquals("我们出去玩吧", c.take())
        assertNull(c.suggestion)
    }

    @Test
    fun 清洗去掉引号换行与复述() {
        assertEquals(
            "我们出去玩吧",
            SmartCompose.clean("“我们出去玩吧”", "今天天气不错，")
        )
        assertEquals(
            "我们出去玩吧",
            SmartCompose.clean("今天天气不错，我们出去玩吧", "今天天气不错，")
        )
        // 换行压成空格：候选格是单行，留着换行只会显示成方块
        assertEquals(
            "出去走走 再回来",
            SmartCompose.clean("出去走走\n再回来", "前文")
        )
    }

    @Test
    fun 清洗超长截断且空结果返回空() {
        val long = "一".repeat(40)
        assertEquals(SmartCompose.MAX_RESULT, SmartCompose.clean(long, "前文")!!.length)
        assertNull(SmartCompose.clean(null, "前文"))
        assertNull(SmartCompose.clean("   ", "前文"))
        assertNull(SmartCompose.clean("“”", "前文"))
    }
}
