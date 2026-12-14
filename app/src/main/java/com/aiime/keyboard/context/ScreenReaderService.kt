package com.aiime.keyboard.context

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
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
        // takeScreenshot() 依赖系统给无障碍服务的截图能力，SDK 里没有可写的公开 flag，
        // 权限由系统按服务连接状态直接放行；这里只记一条日志，失败时从 errCode 反查。
        Diag.d("a11y connected sdk=${Build.VERSION.SDK_INT}")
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
        // 安全输入模式（密码框/银行支付应用）：暂停读屏，避免采集敏感界面
        if (AiImeService.secureInput) return
        val pkg = event?.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == packageName) return
        handler.removeCallbacks(scanTask)
        handler.postDelayed(scanTask, 350)
    }

    private fun scan() {
        if (!AiImeService.isVisible) return
        if (!Prefs.captureEnabled) return
        if (AiImeService.secureInput) return
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isEmpty() || pkg == packageName) return
        val ctx = runCatching { ScreenTextExtractor.extract(this, root) }.getOrNull()
        if (ctx == null) {
            // 节点树被目标应用藏起来了（微信 8.0.52+ 就是空的），或这一页确实没有文字。
            // 记下来，状态栏才能说「读不到」而不是一直等下去。
            Diag.d("scan empty pkg=$pkg children=${root.childCount} cls=${root.className}")
            val label = ScreenTextExtractor.appLabel(this, pkg)
            ScreenContextStore.noteEmpty(pkg, label)
            // 读屏拿不到就换条路：截图 + 本地 OCR（离线，不联网）
            ocrFallback(pkg, label)
            return
        }
        Diag.d("capture ${ctx.appLabel}(${ctx.packageName}) lines=${ctx.lines.size} chat=${ctx.isChat}")
        Diag.d("  tail: " + ctx.lines.takeLast(5).joinToString(" / "))
        ScreenContextStore.update(ctx)
    }

    /**
     * 读屏拿不到文字时的第二条路：截当前屏，在本地认字。
     * 只在真的读不到时才走，正常应用（QQ、设置页）不截图。
     */
    private fun ocrFallback(pkg: String, label: String) {
        // 安全输入模式下绝不截图 OCR（密码/验证码界面不能进 OCR）
        if (AiImeService.secureInput) return
        // 面板（工具/上下文/账号/问 AI）画在输入法窗口里，截图会把面板自己的字当成聊天内容
        if (AiImeService.overlayOpen) return
        ScreenOcr.capture(this, pkg) { lines ->
            if (lines.isEmpty()) return@capture
            ScreenContextStore.update(
                ScreenContext(
                    packageName = pkg,
                    appLabel = label,
                    lines = lines,
                    isChat = lines.size >= 2
                )
            )
        }
    }

    companion object {
        /** 系统没有公开这个 action 常量，但各家 ROM 都认 */
        const val ACTION_ACCESSIBILITY_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"

        @Volatile
        var instance: ScreenReaderService? = null
            private set

        fun isConnected(): Boolean = instance != null

        /**
         * 主动扫一次当前界面。
         *
         * 只靠无障碍事件会有空窗：切进聊天页、键盘弹出，这些事件多半在
         * [AiImeService.isVisible] 变 true 之前就发完了，之后用户不输入就不再有事可等，
         * 于是状态栏永远停在提示语上。键盘弹出时自己补扫一次才是确定的。
         */
        fun requestScan(delayMs: Long = 0L) {
            val svc = instance ?: return
            svc.handler.postDelayed({ svc.scan() }, delayMs)
        }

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
