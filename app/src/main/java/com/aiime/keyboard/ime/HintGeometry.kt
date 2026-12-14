package com.aiime.keyboard.ime

/**
 * 「工具」引导气泡的摆位计算。
 *
 * 气泡要挂在「工具」按钮下方正中，但贴边时不能被屏幕裁掉圆角；
 * 小三角还得一直指着按钮中心，气泡被挤歪时三角要跟着平移。
 * 这几行原来夹在 `showToolsHintOnce()` 里，跟 measure/post 混在一起，
 * 算错了只有装机才看得出来（表现是三角指歪、或气泡右边缘被裁）。
 */
object HintGeometry {

    /**
     * @param bubbleX 气泡左边缘（已夹在 [margin, hostWidth - bubbleWidth - margin] 内）
     * @param caretX 三角自己的 translationX（相对它在气泡内的基准位置）
     * @param bubbleY 气泡顶边（锚点行底部 + gap）
     */
    data class Placement(val bubbleX: Int, val caretX: Int, val bubbleY: Int)

    fun place(
        hostWidth: Int,
        anchorCenter: Int,
        bubbleWidth: Int,
        rowBottom: Int,
        margin: Int,
        caretWidth: Int,
        gap: Int
    ): Placement {
        // 左右各留 margin；hostWidth 极小（还没量完）时也别让区间反转
        val maxX = (hostWidth - bubbleWidth - margin).coerceAtLeast(margin)
        val bubbleX = (anchorCenter - bubbleWidth / 2).coerceIn(margin, maxX)
        // 三角基准落在气泡水平中心，要让它的中心对到按钮中心
        val caretBase = bubbleX + (bubbleWidth - caretWidth) / 2
        val caretX = anchorCenter - caretBase - caretWidth / 2
        return Placement(bubbleX, caretX, rowBottom + gap)
    }
}
