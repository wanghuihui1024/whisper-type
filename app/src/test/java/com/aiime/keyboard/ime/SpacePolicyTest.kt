package com.aiime.keyboard.ime

import org.junit.Assert.assertEquals
import org.junit.Test

/** 空格键的三条分支：攒着、选首候选、打空格。 */
class SpacePolicyTest {

    @Test
    fun `引擎没就绪 空格先攒起来`() {
        assertEquals(
            SpacePolicy.Act.BUFFER,
            SpacePolicy.decide(pendingNotEmpty = true, chinese = true, engineReady = false, composing = false)
        )
    }

    @Test
    fun `攒起来的按键优先于其它分支`() {
        assertEquals(
            SpacePolicy.Act.BUFFER,
            SpacePolicy.decide(pendingNotEmpty = true, chinese = true, engineReady = true, composing = true)
        )
    }

    @Test
    fun `中文组合态 空格选首候选`() {
        assertEquals(
            SpacePolicy.Act.PICK_TOP,
            SpacePolicy.decide(pendingNotEmpty = false, chinese = true, engineReady = true, composing = true)
        )
    }

    @Test
    fun `中文但没在组合 打空格`() {
        assertEquals(
            SpacePolicy.Act.PLAIN,
            SpacePolicy.decide(pendingNotEmpty = false, chinese = true, engineReady = true, composing = false)
        )
    }

    @Test
    fun `英文模式 打空格`() {
        assertEquals(
            SpacePolicy.Act.PLAIN,
            SpacePolicy.decide(pendingNotEmpty = false, chinese = false, engineReady = true, composing = false)
        )
    }

    @Test
    fun `引擎没就绪但列表为空 也打空格`() {
        assertEquals(
            SpacePolicy.Act.PLAIN,
            SpacePolicy.decide(pendingNotEmpty = false, chinese = true, engineReady = false, composing = false)
        )
    }
}
