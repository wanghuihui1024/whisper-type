package com.aiime.keyboard.data

import android.content.Context
import android.content.SharedPreferences
import com.aiime.keyboard.BuildConfig
import org.json.JSONArray

object Prefs {

    private const val NAME = "aiime_prefs"
    private const val NAME_ENCRYPTED = "aiime_prefs_enc"
    private const val KEY_PROVIDERS = "providers"
    private const val KEY_ACTIVE = "active_provider"
    private const val KEY_AUTO = "auto_suggest"
    private const val KEY_COUNT = "suggest_count"
    private const val KEY_TONE = "tone"
    private const val KEY_CAPTURE = "capture_enabled"
    private const val KEY_PREDICT = "predict_enabled"
    private const val KEY_PREDICT_COUNT = "predict_count"
    private const val KEY_SMART = "smart_compose"

    // AI 服务商迁移版本。与 Rime 的 schema 键分开，避免语义串台。
    private const val KEY_AI_SCHEMA = "ai_schema_version"

    /** 2：引入「默认 AI + 试用通道」，服务商从 3 家扩到全量目录
     *  3：术语表统一，账号默认名「试用通道」→「试用 AI」
     *  4：构建参数变化时同步内置通道（含清空 ASR 模型） */
    private const val AI_SCHEMA = 4

    const val ID_BUILTIN = "builtin"
    const val ID_TRIAL = "trial"

    // Rime 相关
    private const val KEY_SEEDED = "seeded"
    private const val KEY_CHINESE = "chinese_mode"
    private const val KEY_RECENT_SYMBOLS = "recent_symbols"
    private const val KEY_SYMBOL_GROUP = "symbol_group"
    private const val KEY_RIME_SCHEMA = "rime_schema"
    private const val KEY_RIME_ASSETS = "rime_assets_version"
    private const val KEY_SELFTEST = "rime_selftest_version"
    private const val KEY_LAYOUT = "keyboard_layout"
    private const val KEY_OCR_AK = "handwriting_ak"
    private const val KEY_OCR_SK = "handwriting_sk"
    private const val KEY_SCHEMA_BEFORE_T9 = "schema_before_t9"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_SKIN_ID = "skin_id"

    const val THEME_AUTO = "auto"
    const val THEME_LIGHT = "light"
    const val THEME_DARK = "dark"

    val TONES = listOf("自然", "简洁", "热情", "幽默")
    val COUNTS = listOf(2, 3, 4)

    const val DEFAULT_SCHEMA = "luna_pinyin"
    const val LAYOUT_QWERTY = "qwerty"
    const val LAYOUT_T9 = "t9"
    const val LAYOUT_T9_WUBI = "t9_wubi"

    private lateinit var sp: SharedPreferences

    fun init(context: Context) {
        if (::sp.isInitialized) return
        // 账号 Key 等敏感配置走加密存储（Keystore）；个别 ROM 失败时回退明文，不影响使用
        sp = SecurePrefs.openWithFallback(context, NAME_ENCRYPTED, NAME)
        if (sp.getInt(KEY_AI_SCHEMA, 0) < AI_SCHEMA) migrateAiProviders()
    }

    /**
     * 首次安装塞两个账号：内置通道（有额度就直接能用）+ 公共试用通道（无 Key 兜底）。
     * 老用户保留原有账号，只补一个内置通道。
     */
    private fun migrateAiProviders() {
        val list = providers().toMutableList()
        var changed = false

        // 早期版本给 WorkBuddy 预置了一个不存在的接口地址，清掉避免误导
        val fixed = list.map { p ->
            var np = p
            if (np.type == ProviderType.WORKBUDDY && np.baseUrl.contains("api.workbuddy.ai")) {
                changed = true
                np = np.copy(baseUrl = "", model = "")
            }
            // 旧默认名跟着术语表改名；用户自己改过的名字不动
            if (np.type == ProviderType.TRIAL && np.name == "试用通道") {
                changed = true
                np = np.copy(name = ProviderType.TRIAL.defaultName)
            }
            np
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

        // 4：老版本只在首次安装时把 BuildConfig 写进内置账号，换 Key / 换模型后
        // 覆盖安装不生效。这里按构建参数刷新一次；ASR 模型允许配置成空（没有 ASR 额度时）。
        val bi = list.indexOfFirst { it.id == ID_BUILTIN && it.type == ProviderType.BUILTIN }
        if (bi >= 0) {
            val old = list[bi]
            val updated = old.copy(
                baseUrl = BuildConfig.AI_BUILTIN_BASE.ifBlank { old.baseUrl },
                model = BuildConfig.AI_BUILTIN_MODEL.ifBlank { old.model },
                apiKey = BuildConfig.AI_BUILTIN_KEY.ifBlank { old.apiKey },
                asrModel = BuildConfig.AI_BUILTIN_ASR_MODEL
            )
            if (updated != old) {
                list[bi] = updated
                changed = true
            }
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

        // 试用通道只是兜底：内置通道一旦有了可用 Key，就切回内置（用户明确选过别的则不动）。
        if (activeId() == ID_TRIAL && list.firstOrNull { it.id == ID_BUILTIN }?.ready == true) {
            sp.edit().putString(KEY_ACTIVE, ID_BUILTIN).apply()
        }

        if (activeId().isBlank() || list.none { it.id == activeId() }) {
            val firstReady = list.firstOrNull { it.ready }
            val fallback = firstReady?.id ?: ID_BUILTIN
            sp.edit().putString(KEY_ACTIVE, fallback).apply()
        }
        sp.edit().putInt(KEY_AI_SCHEMA, AI_SCHEMA).putBoolean(KEY_SEEDED, true).apply()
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

    /**
     * 语音转写用的账号：优先当前账号（前提是它配了语音模型），
     * 否则退到任意一个配了语音模型的账号 —— 用户把 DeepSeek 设成当前账号时，
     * 语音功能不该因为他另配了智谱就用不了。
     */
    fun asrProvider(): Provider? {
        val active = activeProvider()
        if (active?.asrReady == true) return active
        return providers().firstOrNull { it.asrReady }
    }

    /** 「长按删除可清空」这个提示是否已经展示过，只提示一次 */
    var clearHintShown: Boolean
        get() = sp.getBoolean("clear_hint_shown", false)
        set(v) = sp.edit().putBoolean("clear_hint_shown", v).apply()

    // ── 语音识别引擎：在线（默认）/ 离线（本机 Whisper） ────────────────
    const val ASR_ENGINE_ONLINE = "online"
    const val ASR_ENGINE_OFFLINE = "offline"

    /**
     * 默认走离线识别：新装用户没有 API Key，在线识别点了只会报「没有可用的 AI 服务」，
     * 离线识别只要下一次模型就能用，也不用账号。老用户已存的值不受影响，
     * 想用在线识别的在设置 → 语音输入里切回去即可。
     */
    var asrEngine: String
        get() = sp.getString("asr_engine", ASR_ENGINE_OFFLINE) ?: ASR_ENGINE_OFFLINE
        set(v) = sp.edit().putString("asr_engine", v).apply()

    /** 语音翻译：开启后语音识别结果会被翻译成目标语言再上屏 */
    var voiceTranslateEnabled: Boolean
        get() = sp.getBoolean("voice_translate", false)
        set(v) = sp.edit().putBoolean("voice_translate", v).apply()

    /** 语音翻译的目标语言，空表示不翻译 */
    var voiceTranslateTarget: String
        get() = sp.getString("voice_translate_target", "英语") ?: "英语"
        set(v) = sp.edit().putString("voice_translate_target", v).apply()

    /** 语音识别语言/方言；auto 表示交给模型自动判断，其它值为 ISO 码（zh/yue/en…） */
    var voiceLanguage: String
        get() = sp.getString("voice_language", "auto") ?: "auto"
        set(v) = sp.edit().putString("voice_language", v).apply()

    /** 语音识别后是否给出 AI 纠错候选（可点选替换） */
    var voiceFixSuggest: Boolean
        get() = sp.getBoolean("voice_fix_suggest", true)
        set(v) = sp.edit().putBoolean("voice_fix_suggest", v).apply()

    /**
     * 热词纠错：用打字记忆里最常用的词把同音错字改回来。
     * 只在离线识别这条路上生效（在线识别本来就会带热词请求）。
     */
    var voiceHotWordFix: Boolean
        get() = sp.getBoolean("voice_hotword_fix", true)
        set(v) = sp.edit().putBoolean("voice_hotword_fix", v).apply()

    // ── 语音整理强度：原话 / 标准 / 精简 ──────────────────────────────
    const val VOICE_LEVEL_RAW = "raw"
    const val VOICE_LEVEL_STANDARD = "standard"
    const val VOICE_LEVEL_TIGHT = "tight"

    val VOICE_LEVELS = listOf(VOICE_LEVEL_RAW, VOICE_LEVEL_STANDARD, VOICE_LEVEL_TIGHT)

    /**
     * 说完之后怎么整理：原话（一个字不改，只补标点）、标准（改错字、去口水词）、
     * 精简（重组成简洁成稿）。对标 MosMos 的三档精炼。
     */
    var voiceLevel: String
        get() = sp.getString("voice_level", VOICE_LEVEL_STANDARD) ?: VOICE_LEVEL_STANDARD
        set(v) = sp.edit().putString("voice_level", v).apply()

    /** 空格长按说话：按住空格录音，松手上屏。默认开，空格拖光标的旧习惯可在设置里关掉。 */
    var spaceHoldTalk: Boolean
        get() = sp.getBoolean("space_hold_talk", true)
        set(v) = sp.edit().putBoolean("space_hold_talk", v).apply()

    /** 说完直接发送：语音上屏后自动执行宿主的发送动作（聊天场景省一次点击）。 */
    var voiceAutoSend: Boolean
        get() = sp.getBoolean("voice_auto_send", false)
        set(v) = sp.edit().putBoolean("voice_auto_send", v).apply()

    /** 说完给几条更得体的说法：语音上屏后生成 2~3 条改写版，点一下替换。 */
    var voiceReplyAlt: Boolean
        get() = sp.getBoolean("voice_reply_alt", true)
        set(v) = sp.edit().putBoolean("voice_reply_alt", v).apply()

    /** 按应用自动切语气：微信/QQ 走口语短句，邮件/文档走正式完整句，终端不润色。 */
    var sceneTone: Boolean
        get() = sp.getBoolean("scene_tone", true)
        set(v) = sp.edit().putBoolean("scene_tone", v).apply()

    /** 键盘高度百分比（80~120），作用在字母键行高上。 */
    var keyboardHeightPct: Int
        get() = sp.getInt("keyboard_height_pct", 100).coerceIn(80, 120)
        set(v) = sp.edit().putInt("keyboard_height_pct", v.coerceIn(80, 120)).apply()

    /** 剪贴板历史是否加密落盘（默认关：退出即清）。开了才能在重启后接着用。 */
    var clipPersist: Boolean
        get() = sp.getBoolean("clip_persist", false)
        set(v) = sp.edit().putBoolean("clip_persist", v).apply()

    /** 剪贴板历史的加密 JSON（存进加密 SharedPreferences）。 */
    var clipHistoryRaw: String
        get() = sp.getString("clip_history", "") ?: ""
        set(v) = sp.edit().putString("clip_history", v).apply()

    /**
     * 问一下 AI 时是否展示模型思考过程。
     * 开启后能看到推理文字实时滚动，但推理模型会慢很多（实测 1.2s vs 22s）。
     */
    var askShowThinking: Boolean
        get() = sp.getBoolean("ask_show_thinking", true)
        set(v) = sp.edit().putBoolean("ask_show_thinking", v).apply()

    /** 带图片提问时用的模型；留空表示按服务商自动挑一个视觉模型。 */
    var askVisionModel: String
        get() = sp.getString("ask_vision_model", "") ?: ""
        set(v) = sp.edit().putString("ask_vision_model", v.trim()).apply()

    /**
     * 「问一下 AI」多轮对话记忆的 JSON（AiTurn 数组），结构与轮数上限见 AiMemory。
     * 单独两个字段而不是塞进 providers：记忆是会话态数据，跟账号配置生命周期不同。
     */
    var chatMemoryRaw: String
        get() = sp.getString("chat_memory", "") ?: ""
        set(v) = sp.edit().putString("chat_memory", v).apply()

    /** 最后一次对话互动的时间戳；AiMemory 据此判断会话是否已过期（30 分钟）。 */
    var chatMemoryAt: Long
        get() = sp.getLong("chat_memory_at", 0L)
        set(v) = sp.edit().putLong("chat_memory_at", v).apply()

    /** 自定义短语的原始 JSON，具体结构由 PhraseStore 负责解析 */
    var phrasesRaw: String
        get() = sp.getString("phrases", "") ?: ""
        set(v) = sp.edit().putString("phrases", v).apply()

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

    /** 上屏后联想开关。 */
    var predictEnabled: Boolean
        get() = sp.getBoolean(KEY_PREDICT, true)
        set(v) = sp.edit().putBoolean(KEY_PREDICT, v).apply()

    /** 联想候选条数。 */
    var predictCount: Int
        get() = sp.getInt(KEY_PREDICT_COUNT, 6).coerceIn(3, 6)
        set(v) = sp.edit().putInt(KEY_PREDICT_COUNT, v).apply()

    /**
     * AI 边打边补全：打拼音时停一下就让 AI 接一句，作为候选行最左边一格。
     * 默认关——它每次停顿都会发一次请求，属于要花钱的能力，让用户自己开。
     */
    var smartCompose: Boolean
        get() = sp.getBoolean(KEY_SMART, false)
        set(v) = sp.edit().putBoolean(KEY_SMART, v).apply()

    /**
     * 符号页「最近使用」的那一屏：最近上过屏的符号，最新的在前，最多 30 个。
     * 存 JSON 是因为符号里有全角空格、代理对之类，用分隔符拼接容易踩坑。
     */
    var recentSymbols: List<String>
        get() = runCatching {
            val arr = JSONArray(sp.getString(KEY_RECENT_SYMBOLS, "[]") ?: "[]")
            (0 until arr.length()).map { arr.getString(it) }
        }.getOrDefault(emptyList())
        set(v) {
            val arr = JSONArray()
            v.forEach { arr.put(it) }
            sp.edit().putString(KEY_RECENT_SYMBOLS, arr.toString()).apply()
        }

    /** 符号页上次停留的分类（[com.aiime.keyboard.ime.SymbolGroup] 的名字），下次打开接着用。 */
    var symbolGroup: String
        get() = sp.getString(KEY_SYMBOL_GROUP, "") ?: ""
        set(v) = sp.edit().putString(KEY_SYMBOL_GROUP, v).apply()

    /** 中文模式（关掉就是纯英文直通，不经过 Rime）。 */
    var chineseMode: Boolean
        get() = sp.getBoolean(KEY_CHINESE, true)
        set(v) = sp.edit().putBoolean(KEY_CHINESE, v).apply()

    /** 当前输入方案 schema_id：luna_pinyin / double_pinyin_flypy / wubi86 ... */
    var rimeSchema: String
        get() = sp.getString(KEY_RIME_SCHEMA, DEFAULT_SCHEMA) ?: DEFAULT_SCHEMA
        set(v) = sp.edit().putString(KEY_RIME_SCHEMA, v).apply()

    /** 词库解压版本，升级 assets 时递增。 */
    var rimeAssetVersion: Int
        get() = sp.getInt(KEY_RIME_ASSETS, 0)
        set(v) = sp.edit().putInt(KEY_RIME_ASSETS, v).apply()

    /** 明暗模式：auto（跟随系统）/ light / dark。 */
    var themeMode: String
        get() = sp.getString(KEY_THEME_MODE, THEME_AUTO) ?: THEME_AUTO
        set(v) = sp.edit().putString(KEY_THEME_MODE, v).apply()

    /** 键盘皮肤 id，见 Skins.ALL；老用户默认 default，视觉与升级前一致。 */
    var skinId: String
        get() = sp.getString(KEY_SKIN_ID, "default") ?: "default"
        set(v) = sp.edit().putString(KEY_SKIN_ID, v).apply()

    /** 按键音开关。默认开，敲起来才有反馈。 */
    var keySoundEnabled: Boolean
        get() = sp.getBoolean("key_sound_enabled", true)
        set(v) = sp.edit().putBoolean("key_sound_enabled", v).apply()

    /** 按键音强度，0..100。存百分比而不是 0..1 浮点，方便 UI 直接当刻度用。 */
    var keySoundVolume: Int
        get() = sp.getInt("key_sound_volume", 60).coerceIn(0, 100)
        set(v) = sp.edit().putInt("key_sound_volume", v.coerceIn(0, 100)).apply()

    /** 按键音色 id，见 KeySounds.ALL。默认沿用原来的轻脆「嗒」声，老用户无感升级。 */
    var keySoundStyle: String
        get() = sp.getString("key_sound_style", "default") ?: "default"
        set(v) = sp.edit().putString("key_sound_style", v).apply()

    /** 按键震动开关。 */
    var keyHapticEnabled: Boolean
        get() = sp.getBoolean("key_haptic_enabled", true)
        set(v) = sp.edit().putBoolean("key_haptic_enabled", v).apply()

    /** 震动强度，0..100，映射到振幅与时长。 */
    var keyHapticStrength: Int
        get() = sp.getInt("key_haptic_strength", 45).coerceIn(0, 100)
        set(v) = sp.edit().putInt("key_haptic_strength", v.coerceIn(0, 100)).apply()

    /** 键盘布局：qwerty / t9（拼音九宫格）/ t9_wubi（五笔九宫格）。 */
    var keyboardLayout: String
        get() = sp.getString(KEY_LAYOUT, LAYOUT_QWERTY) ?: LAYOUT_QWERTY
        set(v) = sp.edit().putString(KEY_LAYOUT, v).apply()

    /** 切到九宫格前的全键盘方案，切回来时恢复。 */
    var schemaBeforeT9: String
        get() = sp.getString(KEY_SCHEMA_BEFORE_T9, DEFAULT_SCHEMA) ?: DEFAULT_SCHEMA
        set(v) = sp.edit().putString(KEY_SCHEMA_BEFORE_T9, v).apply()

    /** 百度手写识别 API Key / Secret Key。 */
    var handwritingAk: String
        get() = sp.getString(KEY_OCR_AK, "") ?: ""
        set(v) = sp.edit().putString(KEY_OCR_AK, v).apply()

    var handwritingSk: String
        get() = sp.getString(KEY_OCR_SK, "") ?: ""
        set(v) = sp.edit().putString(KEY_OCR_SK, v).apply()

    /**
     * debug 自测上次跑过的词库版本号。
     *
     * 原来是个 boolean：跑过一次就永不再跑，词库更新后想验证新词库只能清数据。
     * 改成按 ASSET_VERSION 记账——词库一变就自动补跑一次，日常启动依旧只跑一次，
     * 不会反复改动用户方案与词频。0 表示还没跑过。
     */
    var rimeSelfTestVersion: Int
        get() = sp.getInt(KEY_SELFTEST, 0)
        set(v) = sp.edit().putInt(KEY_SELFTEST, v).apply()

    /**
     * 首次启动的功能引导（几张可左右滑动的图）已经看过。
     * 第一次打开应用时先展示，之后不再打扰；清数据或重装会重新出现。
     */
    var onboardDone: Boolean
        get() = sp.getBoolean("onboard_done", false)
        set(v) = sp.edit().putBoolean("onboard_done", v).apply()

    // region 版本更新

    /** 上次检查更新的时间戳，用来做节流（默认 12 小时一次）。 */
    var updateLastCheck: Long
        get() = sp.getLong("update_last_check", 0L)
        set(v) = sp.edit().putLong("update_last_check", v).apply()

    /** 「工具」入口的引导气泡只弹一次；弹过就置 true，之后不再打扰。 */
    var toolsHintSeen: Boolean
        get() = sp.getBoolean("tools_hint_seen", false)
        set(v) = sp.edit().putBoolean("tools_hint_seen", v).apply()

    /**
     * 首次使用时的「允许获取无障碍权限？」已经问过一次。
     * 无论用户点了允许还是暂不都置 true：拒绝后不再反复弹，键盘里的
     * 「无障碍权限未获取，点此开启」提示照旧保留。
     */
    var accPromptAnswered: Boolean
        get() = sp.getBoolean("acc_prompt_answered", false)
        set(v) = sp.edit().putBoolean("acc_prompt_answered", v).apply()

    /** 用户点了「稍后再说」的版本号，同一版本不再反复弹窗。 */
    var updateSkippedVersion: String
        get() = sp.getString("update_skipped_version", "") ?: ""
        set(v) = sp.edit().putString("update_skipped_version", v).apply()

    /**
     * 系统下载器里的任务 id（-1 = 没有在跑的任务）。
     *
     * 下载交给系统下载器后，App 进程随时可能被杀，任务 id 必须落盘，
     * 下次启动才能接上「还在下 / 已经下完」的状态。
     *
     * 这几个字段用 commit() 而不是 apply()：apply 是异步写盘，
     * 用户点完「立即更新」立刻把 App 划掉，id 可能还没写进磁盘就丢了，
     * 结果是包还在下、App 却再也接不上。
     */
    var updateDownloadId: Long
        get() = sp.getLong("update_download_id", -1L)
        set(v) { sp.edit().putLong("update_download_id", v).commit() }

    /** 正在下载的包地址：App 丢了任务 id 时，用它去系统下载器里反查。 */
    var updateDownloadUrl: String
        get() = sp.getString("update_download_url", "") ?: ""
        set(v) { sp.edit().putString("update_download_url", v).commit() }

    /** 正在下载 / 已下载的版本号，通知和提示文案要用。 */
    var updateDownloadVersion: String
        get() = sp.getString("update_download_version", "") ?: ""
        set(v) { sp.edit().putString("update_download_version", v).commit() }

    /** 下载包的 sha256（发行版说明里写了才有），下载完成后二次校验。 */
    var updateDownloadSha: String
        get() = sp.getString("update_download_sha", "") ?: ""
        set(v) { sp.edit().putString("update_download_sha", v).commit() }

    /**
     * 期望的 apk 字节数。
     *
     * 系统下载器完成后会删掉任务记录（Android 14+ 的行为），
     * 之后查不到状态，只能靠「文件在不在、大小对不对」判断是否下完。
     */
    var updateDownloadSize: Long
        get() = sp.getLong("update_download_size", 0L)
        set(v) { sp.edit().putLong("update_download_size", v).commit() }

    /** 已下载完成、等着用户确认安装的 apk 绝对路径。 */
    var updatePendingApk: String
        get() = sp.getString("update_pending_apk", "") ?: ""
        set(v) { sp.edit().putString("update_pending_apk", v).commit() }

    // endregion
}
