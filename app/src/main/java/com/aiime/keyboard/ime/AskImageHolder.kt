package com.aiime.keyboard.ime

import com.aiime.keyboard.R
import com.aiime.keyboard.data.Provider

/**
 * 「问 AI」两个面板共用的附图状态。
 *
 * 面板（[AskPanel]）和流式面板（[AskStreamPanel]）共用同一张附图：
 * 在哪个面板点的相册，图就归哪个面板用——提问面板里是「随这条问题发出去」，
 * 流式面板里是「带上图重发上一条」。
 *
 * 以前这堆状态（图本身、目标面板、面板草稿、重建后要不要恢复）摊在服务里，
 * 选图回来的链路跨了 Activity 回调、输入视图重建两处，很难顺着读。
 * 这里只管状态流转，拉起相册、开面板、重发都通过 [Host] 交回服务。
 */
class AskImageHolder(private val host: Host) {

    interface Host {
        /** 拉起相册（服务侧借透明 Activity 中转，因为输入法拿不到 onActivityResult） */
        fun launchPicker()

        /** 提问面板输入框里现有的草稿：选图期间面板可能被重建，回来要接着写 */
        fun panelDraft(): String

        fun openPanel(draft: String)

        /** 流式面板：带上这张图重发上一条问答（问题为空时用默认提示词） */
        fun resendWithImage(provider: Provider)

        /** 流式面板上次用的服务商，退回到当前激活的服务商 */
        fun lastOrActiveProvider(): Provider?

        /** 两个面板的图片按钮/缩略图一起刷新 */
        fun refreshIndicators()

        fun toast(resId: Int)
    }

    /** 当前附图（data URL），null 表示没有 */
    var url: String? = null
        private set

    /** 这次选图是给哪个面板的：true = 提问面板，false = 流式面板 */
    private var targetPanel = true

    private var draft: String? = null

    /** 跨 App 选图回来，输入视图可能被重建，需要在下次可见时把面板恢复回去 */
    private var restorePending = false

    fun start(panel: Boolean) {
        targetPanel = panel
        draft = if (panel) host.panelDraft() else null
        host.launchPicker()
    }

    /** 相册回传。失败路径由 ImagePickActivity 自己提示，这里只处理拿到图的情况。 */
    fun accepted(dataUrl: String) {
        url = dataUrl
        host.refreshIndicators()
        if (targetPanel) {
            // 不管旧面板在不在，都强制回到提问面板：跨 App 选图后输入视图可能被重建。
            // 草稿留到 takeRestoreDraft 再清——输入视图真被重建时要靠它把面板填回去。
            restorePending = true
            host.openPanel(draft ?: "")
        } else {
            draft = null
            val provider = host.lastOrActiveProvider()
            if (provider != null && provider.ready) host.resendWithImage(provider)
        }
        host.toast(R.string.ask_ai_image_added)
    }

    fun clear(silent: Boolean = false) {
        url = null
        host.refreshIndicators()
        if (!silent) host.toast(R.string.ask_ai_image_removed)
    }

    /**
     * 输入会话重新可见时调用。需要恢复面板时返回当时的草稿并清掉标记；
     * 不需要恢复返回 null。
     */
    fun takeRestoreDraft(): String? {
        if (!restorePending) return null
        restorePending = false
        val d = draft ?: ""
        draft = null
        return d
    }

    fun hasRestorePending(): Boolean = restorePending
}
