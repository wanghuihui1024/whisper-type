package com.aiime.keyboard.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderTest {

    @Test
    fun `服务商名称回退与分组顺序`() {
        assertEquals(ProviderType.ZHIPU, ProviderType.of("ZHIPU"))
        assertEquals(ProviderType.CUSTOM, ProviderType.of("NOT_EXIST"))
        assertEquals(ProviderType.CUSTOM, ProviderType.of(null))

        val groups = ProviderType.grouped()
        assertEquals(VendorGroup.BUILTIN, groups.first().first)
        assertEquals(5, groups.size)
    }

    @Test
    fun `获取Key链接优先管理页其次官网`() {
        assertEquals("https://open.bigmodel.cn/usercenter/apikeys", ProviderType.ZHIPU.linkUrl)
        assertEquals("https://pollinations.ai/", ProviderType.TRIAL.linkUrl)
        assertEquals("open.bigmodel.cn", ProviderType.ZHIPU.siteHost)
    }

    @Test
    fun `账号可用性与语音能力分开判断`() {
        assertTrue(Provider(type = ProviderType.TRIAL, apiKey = "").ready)      // 公共通道免 Key
        assertFalse(Provider(type = ProviderType.DEEPSEEK, apiKey = "").ready)
        assertFalse(Provider(type = ProviderType.DEEPSEEK, apiKey = "sk-1", enabled = false).ready)

        assertFalse(Provider(type = ProviderType.DEEPSEEK, apiKey = "sk-1").asrReady) // 纯文本服务商
        assertTrue(Provider(type = ProviderType.ZHIPU, apiKey = "sk-1").asrReady)
        assertTrue(Provider(type = ProviderType.DEEPSEEK, apiKey = "sk-1", asrModel = "custom-asr").asrReady)
    }

    @Test
    fun `已下架的旧语音模型自动迁移`() {
        val old = JSONObject()
            .put("type", "SILICON")
            .put("apiKey", "sk-1")
            .put("asrModel", "TeleAI/TeleSpeechASR")
        assertEquals("XingChenAGI/XingChenASR-V3.2", Provider.fromJson(old).asrModel)

        val kept = JSONObject().put("type", "SILICON").put("asrModel", "my-asr")
        assertEquals("my-asr", Provider.fromJson(kept).asrModel)
    }

    @Test
    fun `展示用缩写与Key尾号`() {
        val p = Provider(name = "超级长名字测试", apiKey = "sk-123456")
        assertEquals("超级长名字测", p.shortName)
        assertEquals("3456", p.keyTail)
        assertEquals("", Provider(apiKey = "1234").keyTail)
    }
}
