package com.aiime.keyboard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.aiime.keyboard.ime.AiImeService

/** 仅 debug 包：用 adb broadcast 驱动键盘，避免盲点坐标（部分机型拦触摸注入）。 */
class DebugPanelsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_HANDWRITING -> AiImeService.instance?.debugToggleHandwriting()
            ACTION_TOOLS -> AiImeService.instance?.debugOpenTools()
            ACTION_ASK -> AiImeService.instance?.debugOpenAsk()
            ACTION_TYPE -> AiImeService.instance?.debugType(
                intent.getStringExtra("keys").orEmpty()
            )
            ACTION_COMMIT -> AiImeService.instance?.debugCommit(
                intent.getStringExtra("text").orEmpty()
            )
            ACTION_PICK -> AiImeService.instance?.debugPick(intent.getIntExtra("index", 0))
            ACTION_CLEAR -> AiImeService.instance?.debugClear()
            ACTION_EXPAND -> AiImeService.instance?.debugToggleExpand()
            ACTION_SCHEMA -> AiImeService.instance?.debugSelectSchema(
                intent.getStringExtra("schema").orEmpty()
            )
            ACTION_DUMP -> AiImeService.instance?.debugDumpBar()
            ACTION_PERF -> AiImeService.instance?.debugDumpPerf()
            ACTION_ACC -> AiImeService.instance?.debugOpenAccessSettings()
            ACTION_UPDATE -> AiImeService.instance?.debugShowUpdate(
                intent.getStringExtra("version").orEmpty()
            )
        }
        Diag.d("debug broadcast ${intent.action} svc=${AiImeService.instance != null}")
    }

    companion object {
        const val ACTION_HANDWRITING = "com.aiime.keyboard.DEBUG_HANDWRITING"
        const val ACTION_TOOLS = "com.aiime.keyboard.DEBUG_TOOLS"
        const val ACTION_ASK = "com.aiime.keyboard.DEBUG_ASK"
        const val ACTION_TYPE = "com.aiime.keyboard.DEBUG_TYPE"
        const val ACTION_COMMIT = "com.aiime.keyboard.DEBUG_COMMIT"
        const val ACTION_PICK = "com.aiime.keyboard.DEBUG_PICK"
        const val ACTION_CLEAR = "com.aiime.keyboard.DEBUG_CLEAR"
        const val ACTION_DUMP = "com.aiime.keyboard.DEBUG_DUMP"
        const val ACTION_PERF = "com.aiime.keyboard.DEBUG_PERF"
        const val ACTION_EXPAND = "com.aiime.keyboard.DEBUG_EXPAND"
        const val ACTION_SCHEMA = "com.aiime.keyboard.DEBUG_SCHEMA"
        const val ACTION_ACC = "com.aiime.keyboard.DEBUG_ACC"
        const val ACTION_UPDATE = "com.aiime.keyboard.DEBUG_UPDATE"
    }
}
