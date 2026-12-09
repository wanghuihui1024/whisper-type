package com.aiime.keyboard.context

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.Diag
import com.aiime.keyboard.ime.AiImeService

/**
 * 读屏服务：只在键盘可见时采集当前界面文字，避免后台偷读。
 * 采集结果放在内存里（[ScreenContextStore]），不落盘。
 */
class ScreenReaderService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val scanTask = Runnable { scan() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        ScreenContextStore.clear()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        handler.removeCallbacks(scanTask)
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!Prefs.captureEnabled) return
        if (!AiImeService.isVisible) return
        val pkg = event?.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == packageName) return
        handler.removeCallbacks(scanTask)
        handler.postDelayed(scanTask, 350)
    }

    private fun scan() {
        if (!AiImeService.isVisible) return
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return
        val ctx = runCatching { ScreenTextExtractor.extract(this, root) }.getOrNull() ?: return
        if (ctx.packageName == packageName) return
        Diag.d("capture ${ctx.appLabel}(${ctx.packageName}) lines=${ctx.lines.size} chat=${ctx.isChat}")
        Diag.d("  tail: " + ctx.lines.takeLast(5).joinToString(" / "))
        ScreenContextStore.update(ctx)
    }

    companion object {
        /** 系统没有公开这个 action 常量，但各家 ROM 都认 */
        const val ACTION_ACCESSIBILITY_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"

        @Volatile
        var instance: ScreenReaderService? = null
            private set

        fun isConnected(): Boolean = instance != null

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, ScreenReaderService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == expected }
        }

        /**
         * 一步跳到本服务的无障碍开关页。
         *
         * 系统不允许应用自己改这个开关（WRITE_SECURE_SETTINGS 是系统签名权限），
         * 能做的极限是「不再让用户去设置里一层层找」：优先直接打开轻语这一条的详情页，
         * 失败再退到无障碍列表，最后退到系统设置首页。返回 true 表示已经跳出去了。
         */
        fun openSettings(context: Context): Boolean {
            val component = ComponentName(context, ScreenReaderService::class.java)
            val detail = Intent(ACTION_ACCESSIBILITY_DETAILS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("android.provider.extra.COMPONENT_NAME", component.flattenToString())
                putExtra(Intent.EXTRA_COMPONENT_NAME, component.flattenToString())
            }
            if (runCatching { context.startActivity(detail) }.isSuccess) return true
            val list = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(list) }.isSuccess) return true
            val root = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching { context.startActivity(root) }.isSuccess
        }
    }
}
