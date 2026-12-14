package com.aiime.keyboard.ime

/**
 * 空格键按下去该干什么。
 *
 * 三分支原本揉在 `onSpace()` 里：引擎没就绪先攒着、中文组合态选首候选、其余打空格。
 * 把「选哪个分支」抽成纯判断，一是能测，二是读代码时不用再顺着 Rime 调用推理。
 */
object SpacePolicy {

    enum class Act {
        /** 引擎还没就绪：空格先记进待处理按键，等 flush 时当正常空格用 */
        BUFFER,

        /** 中文组合态：空格等于选第一个候选（要和候选栏看到的第一项一致） */
        PICK_TOP,

        /** 普通空格：直接上屏一个空格 */
        PLAIN
    }

    fun decide(
        pendingNotEmpty: Boolean,
        chinese: Boolean,
        engineReady: Boolean,
        composing: Boolean
    ): Act = when {
        pendingNotEmpty -> Act.BUFFER
        chinese && engineReady && composing -> Act.PICK_TOP
        else -> Act.PLAIN
    }
}
