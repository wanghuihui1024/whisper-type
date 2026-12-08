package com.aiime.keyboard.theme

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import com.aiime.keyboard.data.Prefs
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 皮肤与明暗模式的唯一出口。
 *
 * 三条规则：
 * 1. 取色只问 [palette]（按当前皮肤 + 当前明暗解析），不要直接读 R.color.*；
 * 2. 明暗模式有三种：跟随系统 / 白天 / 夜间，夜间模式对应用内的 AppCompat 夜间模式；
 * 3. 皮肤或模式一变，通知所有监听者（输入法重绘键盘、设置页重画预览）。
 */
object SkinManager {

    const val MODE_AUTO = "auto"
    const val MODE_LIGHT = "light"
    const val MODE_DARK = "dark"

    private var appContext: Context? = null

    /** 屏幕密度，画圆角背景时用；init 时取一次即可。 */
    var density: Float = 3f
        private set

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    /**
     * 系统深浅色缓存。系统设置里切换「浅色 / 深色」时，
     * 运行中的进程不一定重建，靠 ComponentCallbacks 收到配置变更后再通知键盘重绘。
     */
    private var systemDarkCache = false

    private val systemWatcher = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) {
            val dark = isDarkConfig(newConfig)
            if (dark == systemDarkCache) return
            systemDarkCache = dark
            // 只有「跟随系统」才需要跟着变；显式选了白天/夜间时用户的选择优先
            if (mode() == MODE_AUTO) notifyChanged()
        }

        override fun onLowMemory() = Unit

        override fun onTrimMemory(level: Int) = Unit
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        density = context.resources.displayMetrics.density
        systemDarkCache = readSystemDark()
        runCatching { appContext?.registerComponentCallbacks(systemWatcher) }
        applyAppNightMode()
    }

    // region 状态

    fun mode(): String = when (Prefs.themeMode) {
        MODE_LIGHT, MODE_DARK -> Prefs.themeMode
        else -> MODE_AUTO
    }

    fun setMode(value: String) {
        val next = when (value) {
            MODE_LIGHT, MODE_DARK -> value
            else -> MODE_AUTO
        }
        if (next == mode()) return
        Prefs.themeMode = next
        // 切回「跟随系统」时先对齐一次系统状态，避免拿到切走前的旧值
        systemDarkCache = readSystemDark()
        applyAppNightMode()
        notifyChanged()
    }

    fun skin(): Skin = Skins.byId(Prefs.skinId)

    fun setSkin(id: String) {
        val next = Skins.byId(id)
        if (next.id == skin().id) return
        Prefs.skinId = next.id
        notifyChanged()
    }

    /** 当前是否用夜间配色：显式选了夜间就夜间，选了白天就白天，否则看系统。 */
    fun isDark(): Boolean = when (mode()) {
        MODE_DARK -> true
        MODE_LIGHT -> false
        else -> systemDark()
    }

    /** 系统当前是不是深色（浅色/深色在系统设置里改），跟随系统模式直接用它。 */
    fun systemDark(): Boolean = systemDarkCache

    private fun readSystemDark(): Boolean {
        val ctx = appContext ?: return false
        return isDarkConfig(ctx.resources.configuration)
    }

    private fun isDarkConfig(config: Configuration): Boolean =
        (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** 手动催一次系统状态（个别 ROM 不回调时兜底）。 */
    fun refreshSystem(): Boolean {
        val dark = readSystemDark()
        if (dark != systemDarkCache) {
            systemDarkCache = dark
            if (mode() == MODE_AUTO) notifyChanged()
        }
        return dark
    }

    /** 当前实际生效的取色表。 */
    fun palette(): SkinPalette = skin().palette(isDark())

    /** 模式文案，设置页与皮肤选择器共用。 */
    fun modeLabel(ctx: Context): String = when (mode()) {
        MODE_LIGHT -> ctx.getString(com.aiime.keyboard.R.string.theme_mode_light)
        MODE_DARK -> ctx.getString(com.aiime.keyboard.R.string.theme_mode_dark)
        else -> ctx.getString(com.aiime.keyboard.R.string.theme_mode_auto)
    }

    /** 把三种模式同步给 AppCompat，设置等页面也会跟着换深浅色。 */
    fun applyAppNightMode() {
        AppCompatDelegate.setDefaultNightMode(
            when (mode()) {
                MODE_DARK -> AppCompatDelegate.MODE_NIGHT_YES
                MODE_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    // endregion

    // region 监听

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyChanged() {
        listeners.toList().forEach { runCatching { it() } }
    }

    // endregion
}
