package com.aiime.keyboard.data

import android.content.Context
import android.content.SharedPreferences
import com.aiime.keyboard.BuildConfig
import org.json.JSONArray

object Prefs {

    private const val NAME = "aiime_prefs"
    private const val KEY_PROVIDERS = "providers"
    private const val KEY_ACTIVE = "active_provider"
    private const val KEY_AUTO = "auto_suggest"
    private const val KEY_COUNT = "suggest_count"
    private const val KEY_TONE = "tone"
    private const val KEY_CAPTURE = "capture_enabled"
    private const val KEY_SCHEMA = "schema_version"

    /** 2：引入「默认 AI + 试用通道」，服务商从 3 家扩到全量目录 */
    private const val SCHEMA = 2

    const val ID_BUILTIN = "builtin"
    const val ID_TRIAL = "trial"

    val TONES = listOf("自然", "简洁", "热情", "幽默")
    val COUNTS = listOf(2, 3, 4)

    private lateinit var sp: SharedPreferences

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        if (sp.getInt(KEY_SCHEMA, 0) < SCHEMA) migrate()
    }

    /**
     * 首次安装塞两个账号：内置通道（有额度就直接能用）+ 公共试用通道（无 Key 兜底）。
     * 老用户保留原有账号，只补一个内置通道。
     */
    private fun migrate() {
        val list = providers().toMutableList()
        var changed = false

        // 早期版本给 WorkBuddy 预置了一个不存在的接口地址，清掉避免误导
        val fixed = list.map { p ->
            if (p.type == ProviderType.WORKBUDDY && p.baseUrl.contains("api.workbuddy.ai")) {
                changed = true
                p.copy(baseUrl = "", model = "")
            } else p
        }
        list.clear()
        list.addAll(fixed)

        if (list.none { it.builtin && it.type == ProviderType.BUILTIN }) {
            list.add(
                0,
                Provider(
                    id = ID_BUILTIN,
                    type = ProviderType.BUILTIN,
                    name = ProviderType.BUILTIN.defaultName,
                    baseUrl = ProviderType.BUILTIN.defaultBase,
                    model = ProviderType.BUILTIN.defaultModel,
                    apiKey = BuildConfig.AI_BUILTIN_KEY,
                    builtin = true
                )
            )
            changed = true
        }

        if (list.none { it.id == ID_TRIAL }) {
            list.add(
                Provider(
                    id = ID_TRIAL,
                    type = ProviderType.TRIAL,
                    name = ProviderType.TRIAL.defaultName,
                    baseUrl = ProviderType.TRIAL.defaultBase,
                    model = ProviderType.TRIAL.defaultModel,
                    apiKey = "",
                    builtin = true
                )
            )
            changed = true
        }

        if (changed) saveProviders(list)

        if (activeId().isBlank() || list.none { it.id == activeId() }) {
            val firstReady = list.firstOrNull { it.ready }
            val fallback = firstReady?.id ?: ID_BUILTIN
            sp.edit().putString(KEY_ACTIVE, fallback).apply()
        }
        sp.edit().putInt(KEY_SCHEMA, SCHEMA).apply()
    }

    fun providers(): List<Provider> {
        val raw = sp.getString(KEY_PROVIDERS, "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { Provider.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun saveProviders(list: List<Provider>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        sp.edit().putString(KEY_PROVIDERS, arr.toString()).apply()
        if (list.none { it.id == activeId() }) {
            val next = list.firstOrNull { it.ready } ?: list.firstOrNull()
            sp.edit().putString(KEY_ACTIVE, next?.id.orEmpty()).apply()
        }
    }

    fun upsertProvider(provider: Provider) {
        val list = providers().toMutableList()
        val idx = list.indexOfFirst { it.id == provider.id }
        if (idx >= 0) list[idx] = provider else list.add(provider)
        saveProviders(list)
    }

    fun removeProvider(id: String) {
        val list = providers().filterNot { it.id == id }
        saveProviders(list)
    }

    fun providerById(id: String): Provider? = providers().firstOrNull { it.id == id }

    fun providerOfType(type: ProviderType): Provider? =
        providers().firstOrNull { it.type == type }

    fun activeId(): String = sp.getString(KEY_ACTIVE, "") ?: ""

    fun setActiveId(id: String) = sp.edit().putString(KEY_ACTIVE, id).apply()

    /**
     * 当前用于请求的账号：优先用户选中且可用的，其次任意可用账号，
     * 最后才退回用户选中的那个（即便还没填 Key，好让界面提示「待配置」）。
     */
    fun activeProvider(): Provider? {
        val list = providers()
        val active = list.firstOrNull { it.id == activeId() }
        return active?.takeIf { it.ready }
            ?: list.firstOrNull { it.ready }
            ?: active
    }

    /** 已配置完整、可以真正发请求的账号。 */
    fun readyProviders(): List<Provider> = providers().filter { it.ready }

    var autoSuggest: Boolean
        get() = sp.getBoolean(KEY_AUTO, true)
        set(v) = sp.edit().putBoolean(KEY_AUTO, v).apply()

    var captureEnabled: Boolean
        get() = sp.getBoolean(KEY_CAPTURE, true)
        set(v) = sp.edit().putBoolean(KEY_CAPTURE, v).apply()

    var suggestCount: Int
        get() = sp.getInt(KEY_COUNT, 3).coerceIn(1, 5)
        set(v) = sp.edit().putInt(KEY_COUNT, v).apply()

    var tone: String
        get() = sp.getString(KEY_TONE, TONES.first()) ?: TONES.first()
        set(v) = sp.edit().putString(KEY_TONE, v).apply()
}
