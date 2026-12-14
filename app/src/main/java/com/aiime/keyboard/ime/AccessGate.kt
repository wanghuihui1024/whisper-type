package com.aiime.keyboard.ime

import android.content.Context
import com.aiime.keyboard.Diag
import com.aiime.keyboard.R
import com.aiime.keyboard.context.ScreenReaderService
import com.aiime.keyboard.data.Prefs

/**
 * 无障碍（屏幕读取）权限的引导与状态判断。
 *
 * 这块逻辑原来散在 [AiImeService] 的「顶部状态」里，和状态栏渲染、面板内容混在一起：
 * 「没权限就弹一次询问」「从设置页回来给一句确认」「点了状态栏该去哪」三类判断互相纠缠。
 * 抽出来后只有一个职责 —— **什么时候该请用户去开权限，开了之后怎么反馈**。
 *
 * 状态只有两个：[promptPending]（首次询问正挂在屏幕上）和 [lastEnabled]（上一次观测到的开关值）。
 * 前者会被输入法服务读到，用来暂停「自动生成」——否则面板刚弹出来就被候选层盖住。
 */
class AccessGate(private val host: Host) {

    interface Host {
        fun context(): Context
        fun string(id: Int, vararg args: Any): String
        fun visible(): Boolean
        fun hasBinding(): Boolean

        /** 延时到主线程；`0` 表示立即 post。 */
        fun post(delayMs: Long, block: () -> Unit)
        fun dialog(title: String, message: String?, actions: List<Pair<String, () -> Unit>>)
        fun closePanel()
        fun toast(text: String)
        fun openSettingsPage()
    }

    /** 首次授权询问正挂在屏幕上：这段时间不自动生成，面板会被候选盖掉。 */
    var promptPending = false
        private set

    /** 上一次看到的授权状态；null 表示还没观测过，避免首次弹键盘就误报「已开启」。 */
    private var lastEnabled: Boolean? = null

    /** 无障碍服务是否已连上（能真正读到节点）。 */
    fun connected(): Boolean = ScreenReaderService.isConnected()

    /** 用户是否已在系统里打开这一条开关。 */
    fun enabled(): Boolean = ScreenReaderService.isEnabled(host.context())

    fun openSettingsPage() {
        if (!ScreenReaderService.openSettings(host.context())) {
            host.toast(host.string(R.string.acc_guide_title))
        }
    }

    /** 从设置页返回后发现权限已打开，给一句确认，省得用户怀疑有没有生效。 */
    fun notifyIfJustEnabled() {
        val now = enabled()
        if (lastEnabled == false && now) host.toast(host.string(R.string.acc_enabled_toast))
        lastEnabled = now
    }

    /**
     * 用户主动点「重新生成」时的引导：没读屏权限就先去开，别默默生成一个垃圾结果。
     *
     * @param onProceed 非空时额外给一个「仍然生成」选项（基于已有草稿硬生成）
     */
    fun prompt(onProceed: (() -> Unit)? = null) {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions += host.string(R.string.acc_guide_go) to {
            host.closePanel()
            host.post(200) { openSettingsPage() }
        }
        if (onProceed != null) {
            actions += host.string(R.string.acc_still_generate) to {
                host.closePanel()
                onProceed()
            }
        }
        actions += host.string(R.string.dialog_cancel) to { host.closePanel() }
        host.dialog(
            host.string(R.string.acc_guide_title),
            host.string(R.string.acc_guide_body),
            actions
        )
    }

    /**
     * 首次弹键盘时主动问一次「允许轻语输入法获取无障碍权限？」。
     *
     * 系统不允许应用自己打开这个开关（WRITE_SECURE_SETTINGS 是系统签名权限），
     * 所以「同意」做成一步到位：直接跳到轻语这一条的详情页，用户打开开关、
     * 按返回就回到键盘 —— 不用自己在一层层设置里找。
     * 点了「暂不」同样记下，不再反复打扰；键盘里原有的
     * 「无障碍权限未获取，点此开启」提示保持不变。
     *
     * @return true 表示这次弹了询问面板，调用方应跳过自动生成
     */
    fun promptFirstRun(): Boolean {
        if (Prefs.accPromptAnswered) return false
        if (enabled()) {
            Prefs.accPromptAnswered = true
            return false
        }
        if (!host.hasBinding()) return false
        promptPending = true
        host.post(260) {
            if (!host.visible() || !host.hasBinding()) {
                promptPending = false
                return@post
            }
            Prefs.accPromptAnswered = true
            Diag.d("acc prompt show")
            host.dialog(
                host.string(R.string.acc_first_title),
                host.string(R.string.acc_first_body),
                listOf(
                    // 与首页那个同文案的系统对话框保持同一顺序：左「暂不」右「允许」
                    host.string(R.string.acc_first_later) to {
                        promptPending = false
                        host.closePanel()
                    },
                    host.string(R.string.acc_first_allow) to {
                        promptPending = false
                        host.closePanel()
                        // 立刻跳，不要延迟：拉设置页会让键盘收起，
                        // onFinishInputView 里的 removeCallbacksAndMessages 会把延迟任务清掉
                        openSettingsPage()
                    }
                )
            )
        }
        return true
    }
}
