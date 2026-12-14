package com.aiime.keyboard.ime

/**
 * 上屏后的联想学习状态机。
 *
 * 原来这段逻辑散在 `AiImeService.commit()` 里，跟着 IPC、撤销记录、候选刷新混在一起，
 * 任何一处改动都得整机跑一遍才知道有没有把学习弄坏。它实际上只做一件事：
 * 记住上一个「可学的词」，判断这一次上屏要不要写一条「上一词 → 本次词」。
 *
 * 几条从真实使用里踩出来的规则（改动前先看测试 [CommitLearnerTest]）：
 * - 只从汉字上屏里学。拼音散字、标点、英文、语音长句（> 8 字）都会污染联想，直接跳过。
 * - 跳过不等于清空前文：打「好」、敲个逗号、再打「的」，学的仍是「好 → 的」。
 * - 两次上屏之间敲过空格，学到的词前面要带一个空格，否则联想出来会粘在一起。
 * - 切到英文就把前文忘掉，避免中英混输时学出跨语言的怪搭配。
 */
class CommitLearner {

    /** 一次值得记录的学习：上一词 + 本次词（可能带前导空格） */
    data class Learn(val prev: String, val next: String)

    /** 最近一次有效上屏的词，作为下一次上屏的前文 */
    private var lastWord: String? = null

    /** 两次上屏之间敲过空格：学到的联想词要带上这个空格 */
    private var spaceBeforeNext = false

    /** 供测试和「清空输入框」观察当前前文 */
    val previous: String? get() = lastWord

    /**
     * 记一次上屏。返回需要交给 [PredictEngine][com.aiime.keyboard.ai.PredictEngine] 的学习对，
     * 不需要记录时返回 null（标点、英文、长句、重复词都算不需要）。
     */
    fun onCommit(text: String, chinese: Boolean): Learn? {
        if (!chinese) {
            reset()
            return null
        }
        val blank = text.isEmpty() || text.all { it.isWhitespace() }
        if (blank) {
            // 空格只是分隔符：不清前文，只记下「下一词要带空格」
            if (text.isNotEmpty()) spaceBeforeNext = true
            return null
        }
        val word = text.trim()
        if (!isLearnableWord(word)) return null
        val prev = lastWord
        val learn = if (prev != null && prev != word && isLearnableWord(prev)) {
            Learn(prev, if (spaceBeforeNext && !word.startsWith(" ")) " $word" else word)
        } else {
            null
        }
        lastWord = word
        spaceBeforeNext = false
        return learn
    }

    /** 清空输入框、切输入方案、切语言时把上下文忘掉 */
    fun reset() {
        lastWord = null
        spaceBeforeNext = false
    }

    companion object {
        /**
         * 只从汉字上屏里学习联想，避免拼音散字/标点/语音长句污染用户习惯。
         * 长度上限 8：再长多半是整句语音或 AI 插入的文本，学进去只会让候选变脏。
         */
        fun isLearnableWord(s: String): Boolean =
            s.length in 1..8 && s.all { ch ->
                ch in '\u3400'..'\u9fff' || ch in '\uF900'..'\uFAFF'
            }
    }
}
