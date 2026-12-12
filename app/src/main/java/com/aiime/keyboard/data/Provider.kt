package com.aiime.keyboard.data

import com.aiime.keyboard.BuildConfig
import org.json.JSONObject
import java.util.UUID

/** 服务商分组，只用于界面分节展示。 */
enum class VendorGroup(val label: String) {
    BUILTIN("开箱即用"),
    CN("国内直连"),
    GLOBAL("海外 · 需代理"),
    AGGREGATE("聚合 / 本地"),
    CUSTOM("自定义")
}

/**
 * 内置可选的服务商。全部走 OpenAI 兼容协议，差别只在 Base URL、默认模型、余额接口和能力说明。
 *
 * - [free] 表示该服务商有长期免费额度或免费模型
 * - [price] 只做量级提示，真实价格以官网为准
 * - [keyOptional] 表示可以不带 Key 直接调（公共试用通道）
 * - [site] 官网 / 控制台首页：注册、充值、买套餐都从这里进
 * - [keyPage] API Key 管理页，比首页少点两下；深链改版失效时自动回退到 [site]
 *
 * 新人最常见的卡点是「不知道去哪注册」，所以界面上必须给出可点的官网入口，
 * 而不是让用户自己搜。链接写死在枚举里，改版时只改这一处。
 */
enum class ProviderType(
    val label: String,
    val defaultName: String,
    val defaultBase: String,
    val defaultModel: String,
    /** 余额/积分查询路径（相对 Base URL），null 表示官方未开放 */
    val balancePath: String?,
    val hint: String,
    val group: VendorGroup,
    val free: Boolean = false,
    val price: String = "",
    val keyOptional: Boolean = false,
    /** 官网 / 控制台首页（注册、充值入口），空串表示不展示链接 */
    val site: String = "",
    /** API Key 管理页，空串时回退到 [site] */
    val keyPage: String = "",
    /** 语音识别模型名；空表示这家不提供 ASR（走兜底默认） */
    val defaultAsrModel: String = ""
) {
    BUILTIN(
        label = "内置通道",
        defaultName = "默认 AI",
        defaultBase = BuildConfig.AI_BUILTIN_BASE.ifBlank { "https://open.bigmodel.cn/api/paas/v4" },
        defaultModel = BuildConfig.AI_BUILTIN_MODEL.ifBlank { "glm-4-flash" },
        balancePath = null,
        hint = "装好即可用的内置通道，由开发者统一提供额度。\n如果你自己部署了转发代理，把地址填这里即可。",
        group = VendorGroup.BUILTIN,
        free = true,
        price = "内置额度",
        site = "https://open.bigmodel.cn/",
        keyPage = "https://open.bigmodel.cn/usercenter/apikeys",
        // 内置通道可能是转发代理，也可能只有文本额度；ASR 模型交给构建参数决定。
        defaultAsrModel = BuildConfig.AI_BUILTIN_ASR_MODEL
    ),
    TRIAL(
        label = "公共试用通道",
        defaultName = "试用 AI",
        defaultBase = "https://text.pollinations.ai/openai",
        defaultModel = "openai",
        balancePath = null,
        hint = "第三方公共接口，无需 API Key，有限速、可能随时失效。\n只用来验证流程，长期使用请配置下面任意一家。",
        group = VendorGroup.BUILTIN,
        free = true,
        price = "免费 · 限速",
        keyOptional = true,
        site = "https://pollinations.ai/"
    ),
    ZHIPU(
        label = "智谱 GLM",
        defaultName = "智谱",
        defaultBase = "https://open.bigmodel.cn/api/paas/v4",
        defaultModel = "glm-4-flash",
        balancePath = null,
        hint = "GLM-4 系列 Flash 档长期免费、并发 30，中文润色表现好。\nKey 在 bigmodel.cn 控制台获取。",
        group = VendorGroup.CN,
        free = true,
        price = "Flash 档 0 元",
        site = "https://open.bigmodel.cn/",
        keyPage = "https://open.bigmodel.cn/usercenter/apikeys",
        defaultAsrModel = "glm-asr-2512"
    ),
    DEEPSEEK(
        label = "DeepSeek",
        defaultName = "DeepSeek",
        defaultBase = "https://api.deepseek.com",
        defaultModel = "deepseek-chat",
        balancePath = "/user/balance",
        hint = "Base URL 到域名即可，自带余额查询接口（/user/balance）。\n输入约 ¥1~2 / 百万 token，性价比高。",
        group = VendorGroup.CN,
        price = "¥1~8 / 百万 token",
        site = "https://platform.deepseek.com/",
        keyPage = "https://platform.deepseek.com/api_keys"
    ),
    DOUBAO(
        label = "豆包 · 火山方舟",
        defaultName = "豆包",
        defaultBase = "https://ark.cn-beijing.volces.com/api/v3",
        defaultModel = "doubao-1.5-pro-32k-250115",
        balancePath = null,
        hint = "模型可填接入点 ID（ep-xxxxxxxx），需先在方舟控制台开通。\nflash 档约 ¥0.15 / 百万 token，是最便宜的一档。",
        group = VendorGroup.CN,
        price = "flash 档 ¥0.15 起",
        site = "https://console.volcengine.com/ark",
        keyPage = "https://console.volcengine.com/ark/region:ark+cn-beijing/apiKey"
    ),
    QWEN(
        label = "通义千问 · 百炼",
        defaultName = "通义千问",
        defaultBase = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        defaultModel = "qwen-flash",
        balancePath = null,
        hint = "阿里云百炼兼容模式地址，新用户各模型送 100 万 token。\n模型名可换 qwen-plus / qwen-max 等。",
        group = VendorGroup.CN,
        free = true,
        price = "flash 档 ¥0.8 起",
        site = "https://bailian.console.aliyun.com/",
        keyPage = "https://bailian.console.aliyun.com/"
    ),
    KIMI(
        label = "Kimi · 月之暗面",
        defaultName = "Kimi",
        defaultBase = "https://api.moonshot.cn/v1",
        defaultModel = "moonshot-v1-8k",
        balancePath = null,
        hint = "长上下文见长，日常回消息用 8k 档即可。\n模型名请按控制台「模型列表」填写。",
        group = VendorGroup.CN,
        price = "¥4~13 / 百万 token",
        site = "https://platform.moonshot.cn/",
        keyPage = "https://platform.moonshot.cn/console/api-keys"
    ),
    MINIMAX(
        label = "MiniMax",
        defaultName = "MiniMax",
        defaultBase = "https://api.minimax.chat/v1",
        defaultModel = "MiniMax-Text-01",
        balancePath = null,
        hint = "对新用户有赠送额度，长上下文能力不错。",
        group = VendorGroup.CN,
        price = "¥1~4 / 百万 token",
        site = "https://platform.minimaxi.com/",
        keyPage = "https://platform.minimaxi.com/user-center/basic-information/interface-key"
    ),
    HUNYUAN(
        label = "腾讯混元",
        defaultName = "混元",
        defaultBase = "https://api.hunyuan.cloud.tencent.com/v1",
        defaultModel = "hunyuan-turbo",
        balancePath = null,
        hint = "腾讯云控制台开通后可用，适合已经在用腾讯云的开发者。",
        group = VendorGroup.CN,
        price = "¥5~20 / 百万 token",
        site = "https://console.cloud.tencent.com/hunyuan",
        keyPage = "https://console.cloud.tencent.com/hunyuan/api-key"
    ),
    QIANFAN(
        label = "文心 · 百度千帆",
        defaultName = "文心一言",
        defaultBase = "https://qianfan.baidubce.com/v2",
        defaultModel = "ernie-speed-8k",
        balancePath = null,
        hint = "ERNIE-Speed 档永久免费、QPS 50，适合高频轻量调用。",
        group = VendorGroup.CN,
        free = true,
        price = "Speed 档免费",
        site = "https://console.bce.baidu.com/qianfan/overview",
        keyPage = "https://console.bce.baidu.com/iam/#/iam/apikey/list"
    ),
    SPARK(
        label = "讯飞星火",
        defaultName = "星火",
        defaultBase = "https://spark-api-open.xf-yun.com/v1",
        defaultModel = "lite",
        balancePath = null,
        hint = "Spark Lite 永久免费，但 QPS 只有 2，别拿来刷量。",
        group = VendorGroup.CN,
        free = true,
        price = "Lite 档免费",
        site = "https://console.xfyun.cn/",
        keyPage = "https://console.xfyun.cn/services/bmx1"
    ),
    STEPFUN(
        label = "阶跃星辰 Step",
        defaultName = "阶跃",
        defaultBase = "https://api.stepfun.com/v1",
        defaultModel = "step-2-16k",
        balancePath = null,
        hint = "多模态见长，纯文本回复也可以用。",
        group = VendorGroup.CN,
        price = "按量计费",
        site = "https://platform.stepfun.com/",
        keyPage = "https://platform.stepfun.com/interface-key"
    ),
    SILICON(
        label = "硅基流动 SiliconFlow",
        defaultName = "硅基流动",
        defaultBase = "https://api.siliconflow.cn/v1",
        defaultModel = "Qwen/Qwen3-8B",
        balancePath = null,
        hint = "一个 Key 可调 Qwen / DeepSeek / GLM 等开源模型，部分小模型免费。\n语音识别默认 FunAudioLLM/SenseVoiceSmall（免费）；要方言可换 XingChenASR-V3.2（免费，60 种方言）。",
        group = VendorGroup.AGGREGATE,
        free = true,
        price = "部分模型 0 元",
        site = "https://cloud.siliconflow.cn/",
        keyPage = "https://cloud.siliconflow.cn/account/ak",
        defaultAsrModel = "FunAudioLLM/SenseVoiceSmall"
    ),
    MODELSCOPE(
        label = "魔搭 ModelScope",
        defaultName = "魔搭",
        defaultBase = "https://api-inference.modelscope.cn/v1",
        defaultModel = "Qwen/Qwen3-8B",
        balancePath = null,
        hint = "阿里达摩院社区，每天 2000 次免费调用，需绑定实名阿里云账号。",
        group = VendorGroup.AGGREGATE,
        free = true,
        price = "2000 次 / 天",
        site = "https://modelscope.cn/",
        keyPage = "https://modelscope.cn/my/myaccesstoken"
    ),
    OPENROUTER(
        label = "OpenRouter",
        defaultName = "OpenRouter",
        defaultBase = "https://openrouter.ai/api/v1",
        defaultModel = "openrouter/free",
        balancePath = "/credits",
        hint = "一个 Key 调全网模型，模型名带 :free 后缀的免费。国内直连较慢。",
        group = VendorGroup.GLOBAL,
        free = true,
        price = "有免费模型",
        site = "https://openrouter.ai/",
        keyPage = "https://openrouter.ai/settings/keys"
    ),
    GROQ(
        label = "Groq",
        defaultName = "Groq",
        defaultBase = "https://api.groq.com/openai/v1",
        defaultModel = "llama-3.3-70b-versatile",
        balancePath = null,
        hint = "推理速度极快（500+ token/s），首字延迟最低；国内需代理。",
        group = VendorGroup.GLOBAL,
        free = true,
        price = "免费层 1000 次 / 天",
        site = "https://console.groq.com/",
        keyPage = "https://console.groq.com/keys"
    ),
    OPENAI(
        label = "OpenAI",
        defaultName = "OpenAI",
        defaultBase = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
        balancePath = null,
        hint = "官方接口，国内无法直连，需自备代理。",
        group = VendorGroup.GLOBAL,
        price = "$0.15 起 / 百万 token",
        site = "https://platform.openai.com/",
        keyPage = "https://platform.openai.com/api-keys"
    ),
    GEMINI(
        label = "Google Gemini",
        defaultName = "Gemini",
        defaultBase = "https://generativelanguage.googleapis.com/v1beta/openai",
        defaultModel = "gemini-2.0-flash",
        balancePath = null,
        hint = "Google 的 OpenAI 兼容层，有免费层，国内需代理。",
        group = VendorGroup.GLOBAL,
        free = true,
        price = "有免费层",
        site = "https://aistudio.google.com/",
        keyPage = "https://aistudio.google.com/apikey"
    ),
    OLLAMA(
        label = "本地 Ollama",
        defaultName = "本地模型",
        defaultBase = "http://127.0.0.1:11434/v1",
        defaultModel = "qwen2.5:7b",
        balancePath = null,
        hint = "手机端基本跑不动，适合把 Ollama 跑在电脑上、局域网反代给手机。\nKey 随便填一个非空值即可。",
        group = VendorGroup.AGGREGATE,
        site = "https://ollama.com/",
        keyPage = "https://ollama.com/search"
    ),
    WORKBUDDY(
        label = "WorkBuddy",
        defaultName = "WorkBuddy",
        defaultBase = "",
        defaultModel = "",
        balancePath = null,
        hint = "个人版不对外提供 API Key。\n只有企业版/开放平台控制台给出的地址、模型 ID、密钥才能填这里。",
        group = VendorGroup.CUSTOM
    ),
    CUSTOM(
        label = "自定义（OpenAI 兼容）",
        defaultName = "自定义模型",
        defaultBase = "",
        defaultModel = "",
        balancePath = null,
        hint = "任何兼容 /chat/completions 的服务：中转站、自建代理、局域网服务。",
        group = VendorGroup.CUSTOM
    );

    /** 点「获取 Key」时打开的地址：优先直达 Key 管理页，没有就回官网首页。 */
    val linkUrl: String get() = keyPage.ifBlank { site }

    /** 去掉协议头的域名，用于说明文案（bigmodel.cn 比完整 URL 更好读）。 */
    val siteHost: String
        get() = site.removePrefix("https://").removePrefix("http://").trimEnd('/')

    companion object {
        fun of(name: String?): ProviderType =
            entries.firstOrNull { it.name == name } ?: CUSTOM

        /** 界面上按分组顺序展示。 */
        fun grouped(): List<Pair<VendorGroup, List<ProviderType>>> =
            VendorGroup.entries.mapNotNull { g ->
                entries.filter { it.group == g }.takeIf { it.isNotEmpty() }?.let { g to it }
            }
    }
}

data class Provider(
    val id: String = UUID.randomUUID().toString(),
    val type: ProviderType = ProviderType.DEEPSEEK,
    val name: String = type.defaultName,
    val baseUrl: String = type.defaultBase,
    val model: String = type.defaultModel,
    val apiKey: String = "",
    val enabled: Boolean = true,
    /** 内置账号：可编辑、可停用，但不允许删除，避免用户把默认通道删没了 */
    val builtin: Boolean = false,
    /** 语音识别模型，空则用该服务商的默认值；两种都空时兜底 glm-asr-2512 */
    val asrModel: String = type.defaultAsrModel
) {
    val ready: Boolean
        get() = enabled && baseUrl.isNotBlank() && model.isNotBlank() &&
            (apiKey.isNotBlank() || type.keyOptional)

    /** 实际发请求用的语音模型名；空表示这家账号没配语音识别模型 */
    val asrModelName: String get() = asrModel.ifBlank { type.defaultAsrModel }

    /**
     * 语音转写是否可用：账号本身可用 + 有语音模型。
     * 只判断 [ready] 是不够的 —— DeepSeek / Kimi 这类纯文本服务商账号是「可用」的，
     * 但没有 ASR 模型，发 /audio/transcriptions 只会拿到 404。
     */
    val asrReady: Boolean get() = ready && asrModelName.isNotBlank()

    val shortName: String get() = name.take(6)
    val keyTail: String get() = if (apiKey.length <= 4) "" else apiKey.takeLast(4)

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("type", type.name)
        put("name", name)
        put("baseUrl", baseUrl)
        put("model", model)
        put("apiKey", apiKey)
        put("enabled", enabled)
        put("builtin", builtin)
        put("asrModel", asrModel)
    }

    companion object {
        /**
         * 硅基流动已从 /v1/models 下架的旧默认 ASR 模型（仍能调用但随时失效）。
         * 读配置时自动迁移到当前默认，否则老用户会一直泡在这个下架模型上。
         */
        private const val DEPRECATED_TELE_ASR = "TeleAI/TeleSpeechASR"

        fun fromJson(o: JSONObject): Provider {
            val type = ProviderType.of(o.optString("type"))
            val storedAsr = o.optString("asrModel")
            return Provider(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                type = type,
                name = o.optString("name").ifBlank { type.defaultName },
                baseUrl = o.optString("baseUrl"),
                model = o.optString("model"),
                apiKey = o.optString("apiKey"),
                enabled = o.optBoolean("enabled", true),
                builtin = o.optBoolean("builtin", false),
                asrModel = if (storedAsr.isBlank() || storedAsr == DEPRECATED_TELE_ASR) type.defaultAsrModel
                else storedAsr
            )
        }
    }
}

/** 账号信息：优先远端真实数据，其次本地统计。 */
data class AccountInfo(
    val providerId: String,
    val userName: String? = null,
    val balanceText: String? = null,
    val remote: Boolean = false,
    val note: String? = null
)
