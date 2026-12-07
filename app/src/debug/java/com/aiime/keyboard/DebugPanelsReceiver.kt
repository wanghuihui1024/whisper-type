package com.aiime.keyboard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.aiime.keyboard.ime.AiImeService

/** 仅 debug 包：用 adb broadcast 打开/关闭手写面板，避免盲点坐标。 */
class DebugPanelsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_HANDWRITING -> AiImeService.instance?.debugToggleHandwriting()
            ACTION_TOOLS -> AiImeService.instance?.debugOpenTools()
            ACTION_ASK -> AiImeService.instance?.debugOpenAsk()
        }
        Diag.d("debug broadcast ${intent.action} svc=${AiImeService.instance != null}")
    }

    companion object {
        const val ACTION_HANDWRITING = "com.aiime.keyboard.DEBUG_HANDWRITING"
        const val ACTION_TOOLS = "com.aiime.keyboard.DEBUG_TOOLS"
        const val ACTION_ASK = "com.aiime.keyboard.DEBUG_ASK"
    }
}
