package com.aiime.keyboard.ime

import com.aiime.keyboard.data.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AskImageHolderTest {

    private class FakeHost : AskImageHolder.Host {
        var pickerLaunched = 0
        var draft = ""
        val opened = mutableListOf<String>()
        val resent = mutableListOf<Provider>()
        var provider: Provider? = Provider(apiKey = "k")
        var refreshed = 0
        val toasts = mutableListOf<Int>()

        override fun launchPicker() {
            pickerLaunched++
        }

        override fun panelDraft(): String = draft

        override fun openPanel(draft: String) {
            opened += draft
        }

        override fun resendWithImage(provider: Provider) {
            resent += provider
        }

        override fun lastOrActiveProvider(): Provider? = provider

        override fun refreshIndicators() {
            refreshed++
        }

        override fun toast(resId: Int) {
            toasts += resId
        }
    }

    @Test
    fun 面板选图回来后带着原草稿重新打开面板() {
        val host = FakeHost().apply { draft = "帮我看看这段" }
        val holder = AskImageHolder(host)

        holder.start(panel = true)
        assertEquals(1, host.pickerLaunched)

        holder.accepted("data:image/png;base64,AAA")

        assertEquals("data:image/png;base64,AAA", holder.url)
        assertEquals(listOf("帮我看看这段"), host.opened)
        assertEquals("帮我看看这段", holder.takeRestoreDraft())
        // 取过一次就清掉，避免下次弹键盘又重复打开
        assertNull(holder.takeRestoreDraft())
        assertFalse(holder.hasRestorePending())
        assertEquals(1, host.toasts.size)
        assertTrue(host.resent.isEmpty())
    }

    @Test
    fun 草稿为空时用空串打开面板() {
        val host = FakeHost()
        val holder = AskImageHolder(host)

        holder.start(panel = true)
        holder.accepted("data:x")

        assertEquals(listOf(""), host.opened)
    }

    @Test
    fun 流式面板选图后直接带图重发不打开面板() {
        val host = FakeHost()
        val holder = AskImageHolder(host)

        holder.start(panel = false)
        holder.accepted("data:x")

        assertEquals(1, host.resent.size)
        assertTrue(host.opened.isEmpty())
        assertFalse(holder.hasRestorePending())
        assertNull(holder.takeRestoreDraft())
    }

    @Test
    fun 服务商未配置时不重发但图仍挂上() {
        val host = FakeHost().apply { provider = Provider(apiKey = "") }
        val holder = AskImageHolder(host)

        holder.start(panel = false)
        holder.accepted("data:x")

        assertEquals("data:x", holder.url)
        assertTrue(host.resent.isEmpty())
        assertEquals(1, host.toasts.size)
    }

    @Test
    fun 没有服务商时不重发也不崩() {
        val host = FakeHost().apply { provider = null }
        val holder = AskImageHolder(host)

        holder.start(panel = false)
        holder.accepted("data:x")

        assertTrue(host.resent.isEmpty())
        assertEquals("data:x", holder.url)
    }

    @Test
    fun 清空附图会刷新两个面板的指示() {
        val host = FakeHost()
        val holder = AskImageHolder(host)
        holder.start(panel = true)
        holder.accepted("data:x")
        val before = host.refreshed

        holder.clear()
        assertNull(holder.url)
        assertTrue(host.refreshed > before)
        assertEquals(2, host.toasts.size)
    }

    @Test
    fun 静默清空不弹提示() {
        val host = FakeHost()
        val holder = AskImageHolder(host)
        holder.start(panel = true)
        holder.accepted("data:x")
        val toastsBefore = host.toasts.size

        holder.clear(silent = true)
        assertEquals(toastsBefore, host.toasts.size)
        assertNull(holder.url)
    }

    @Test
    fun 没选过图时取恢复草稿返回空() {
        val holder = AskImageHolder(FakeHost())
        assertNull(holder.takeRestoreDraft())
        assertFalse(holder.hasRestorePending())
    }
}
