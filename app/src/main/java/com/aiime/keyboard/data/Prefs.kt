package com.aiime.keyboard.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

object Prefs {

    private const val NAME = "aiime_prefs"
    private const val KEY_PROVIDERS = "providers"
    private const val KEY_ACTIVE = "active_provider"
    private const val KEY_AUTO = "auto_suggest"
    private const val KEY_COUNT = "suggest_count"
    private const val KEY_TONE = "tone"
    private const val KEY_CAPTURE = "capture_enabled"
    private const val KEY_SEEDED = "seeded"
    private const val KEY_CHINESE = "chinese_mode"
    private const val KEY_SCHEMA = "rime_schema"
    private const val KEY_RIME_ASSETS = "rime_assets_version"
    private const val KEY_SELFTEST = "rime_selftest_done"

    val TONES = listOf("自然", "简洁", "热情", "幽默")
    val COUNTS = listOf(2, 3, 4)

    const val DEFAULT_SCHEMA = "luna_pinyin"

    private lateinit var sp: SharedPreferences

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        if (!sp.getBoolean(KEY_SEEDED, false)) seed() else migrate()
    }

    private fun seed() {
        val list = listOf(
            Provider(
                id = "deepseek",
                type = ProviderType.DEEPSEEK,
                name = "DeepSeek",
                baseUrl = ProviderType.DEEPSEEK.defaultBase,
                model = ProviderType.DEEPSEEK.defaultModel
            ),
            Provider(
                id = "doubao",
                type = ProviderType.DOUBAO,
                name = "豆包",
                baseUrl = ProviderType.DOUBAO.defaultBase,
                model = ProviderType.DOUBAO.defaultModel
            ),
            Provider(
                id = "workbuddy",
                type = ProviderType.WORKBUDDY,
                name = "WorkBuddy",
                baseUrl = ProviderType.WORKBUDDY.defaultBase,
                model = ProviderType.WORKBUDDY.defaultModel
            )
        )
        saveProviders(list)
        sp.edit().putString(KEY_ACTIVE, "deepseek").putBoolean(KEY_SEEDED, true).apply()
    }

    /** 早期版本给 WorkBuddy 预置了一个并不存在的接口地址，这里清掉，避免误导。 */
    private fun migrate() {
        val list = providers()
        var changed = false
        val fixed = list.map { p ->
            if (p.type == ProviderType.WORKBUDDY && p.baseUrl.contains("api.workbuddy.ai")) {
                changed = true
                p.copy(baseUrl = "", model = "")
            } else {
                p
            }
        }
        if (changed) saveProviders(fixed)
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
        if (activeId() !in list.map { it.id }) {
            list.firstOrNull()?.let { sp.edit().putString(KEY_ACTIVE, it.id).apply() }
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
        if (activeId() == id) {
            list.firstOrNull()?.let { sp.edit().putString(KEY_ACTIVE, it.id).apply() }
        }
    }

    fun activeId(): String = sp.getString(KEY_ACTIVE, "") ?: ""

    fun setActiveId(id: String) = sp.edit().putString(KEY_ACTIVE, id).apply()

    /** 当前可用于请求的账号；优先用户选中且配置完整的，其次任意可用账号。 */
    fun activeProvider(): Provider? {
        val list = providers()
        return list.firstOrNull { it.id == activeId() && it.ready }
            ?: list.firstOrNull { it.ready }
            ?: list.firstOrNull { it.id == activeId() }
    }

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

    /** 中文模式（关掉就是纯英文直通，不经过 Rime）。 */
    var chineseMode: Boolean
        get() = sp.getBoolean(KEY_CHINESE, true)
        set(v) = sp.edit().putBoolean(KEY_CHINESE, v).apply()

    /** 当前输入方案 schema_id：luna_pinyin / double_pinyin_flypy / wubi86 ... */
    var rimeSchema: String
        get() = sp.getString(KEY_SCHEMA, DEFAULT_SCHEMA) ?: DEFAULT_SCHEMA
        set(v) = sp.edit().putString(KEY_SCHEMA, v).apply()

    /** 词库解压版本，升级 assets 时递增。 */
    var rimeAssetVersion: Int
        get() = sp.getInt(KEY_RIME_ASSETS, 0)
        set(v) = sp.edit().putInt(KEY_RIME_ASSETS, v).apply()

    /** debug 自测只跑一次，避免每次启动都改动用户方案与词频。 */
    var rimeSelfTestDone: Boolean
        get() = sp.getBoolean(KEY_SELFTEST, false)
        set(v) = sp.edit().putBoolean(KEY_SELFTEST, v).apply()
}
