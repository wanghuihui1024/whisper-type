package com.aiime.keyboard.data

import org.json.JSONObject
import java.util.UUID

/**
 * 支持的服务类型。三类官方客户端 + 一个自定义 OpenAI 兼容端点。
 */
enum class ProviderType(
    val label: String,
    val defaultName: String,
    val defaultBase: String,
    val defaultModel: String,
    /** 余额/积分查询路径（相对 Base URL），null 表示官方未开放 */
    val balancePath: String?,
    val hint: String
) {
    DEEPSEEK(
        label = "DeepSeek",
        defaultName = "DeepSeek",
        defaultBase = "https://api.deepseek.com",
        defaultModel = "deepseek-chat",
        balancePath = "/user/balance",
        hint = "Base URL 到域名即可，自带余额查询接口（/user/balance）"
    ),
    DOUBAO(
        label = "豆包 · 火山方舟",
        defaultName = "豆包",
        defaultBase = "https://ark.cn-beijing.volces.com/api/v3",
        defaultModel = "doubao-1.5-pro-32k-250115",
        balancePath = null,
        hint = "模型可填接入点 ID（ep-xxxxxxxx）；火山方舟未开放余额接口"
    ),
    WORKBUDDY(
        label = "WorkBuddy",
        defaultName = "WorkBuddy",
        defaultBase = "",
        defaultModel = "",
        balancePath = null,
        hint = "WorkBuddy 桌面端用登录态访问内部服务，不对外提供 API Key。\n只有企业版/开放平台控制台（开发者中心 → API 密钥）给出的地址、模型 ID、密钥才能填这里；个人版请改用 DeepSeek 或豆包。"
    ),
    CUSTOM(
        label = "自定义（OpenAI 兼容）",
        defaultName = "自定义模型",
        defaultBase = "",
        defaultModel = "",
        balancePath = null,
        hint = "任何兼容 /chat/completions 的服务，如中转站、本地 Ollama 反代"
    );

    companion object {
        fun of(name: String?): ProviderType =
            entries.firstOrNull { it.name == name } ?: CUSTOM
    }
}

data class Provider(
    val id: String = UUID.randomUUID().toString(),
    val type: ProviderType = ProviderType.DEEPSEEK,
    val name: String = type.defaultName,
    val baseUrl: String = type.defaultBase,
    val model: String = type.defaultModel,
    val apiKey: String = "",
    val enabled: Boolean = true
) {
    val ready: Boolean get() = enabled && apiKey.isNotBlank() && baseUrl.isNotBlank() && model.isNotBlank()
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
    }

    companion object {
        fun fromJson(o: JSONObject) = Provider(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            type = ProviderType.of(o.optString("type")),
            name = o.optString("name").ifBlank { ProviderType.of(o.optString("type")).defaultName },
            baseUrl = o.optString("baseUrl"),
            model = o.optString("model"),
            apiKey = o.optString("apiKey"),
            enabled = o.optBoolean("enabled", true)
        )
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
