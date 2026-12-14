package com.aiime.keyboard.data

import android.content.Context
import com.aiime.keyboard.Diag
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.AEADBadTagException

/**
 * 配置备份与恢复：账号配置（含 API Key）、手写 OCR 密钥、自定义短语、候选/联想学习数据。
 *
 * 导出内容用「用户密码」做 PBKDF2(120k) + AES-256-GCM 加密后输出 Base64 文本，
 * 可在新设备上用同一密码恢复。密码不落盘、不走网络；换机时把文本（或文件）传过去即可。
 * 不导出用量统计、UI 外观等低价值或设备相关配置。
 */
object BackupManager {

    const val FORMAT_VERSION = 1

    /** 导出为加密后的 Base64 文本。密码至少 6 位，太弱直接拒绝。 */
    fun export(context: Context, password: String): String {
        require(password.length >= 6) { "导出密码至少需要 6 位" }
        val root = JSONObject()
        root.put("v", FORMAT_VERSION)
        root.put("exportedAt", System.currentTimeMillis())

        val cfg = JSONObject()
        cfg.put("providers", JSONArray(Prefs.providers().map { it.toJson() }))
        cfg.put("activeProvider", Prefs.activeId())
        cfg.put("phrases", Prefs.phrasesRaw)
        cfg.put("handwritingAk", Prefs.handwritingAk)
        cfg.put("handwritingSk", Prefs.handwritingSk)
        root.put("cfg", cfg)

        val learn = JSONObject()
        learn.put("candidate", CandidateMemory.exportRaw())
        learn.put("predict", PredictMemory.exportRaw())
        root.put("learn", learn)

        val plain = root.toString().toByteArray(Charsets.UTF_8)
        return BackupCrypto.encode(plain, password)
    }

    /** 导入并恢复。返回 null 表示成功，否则返回给用户看的错误信息。 */
    fun import(context: Context, payload: String, password: String): String? {
        return try {
            val root = JSONObject(String(BackupCrypto.decode(payload, password), Charsets.UTF_8))
            if (root.optInt("v") != FORMAT_VERSION) return "备份格式版本不兼容，请用新版轻语输入法重新导出"
            val cfg = root.optJSONObject("cfg") ?: return "备份内容缺失配置，已取消导入"
            val providers = cfg.optJSONArray("providers")
                ?.let { arr -> (0 until arr.length()).map { Provider.fromJson(arr.getJSONObject(it)) } }
                ?: emptyList()
            val active = cfg.optString("activeProvider", "")
            val phrases = cfg.optString("phrases", "")
            val learn = root.optJSONObject("learn")
            val candidateRaw = learn?.optString("candidate", "{}") ?: "{}"
            val predictRaw = learn?.optString("predict", "{}") ?: "{}"

            // 先快照当前数据，写回失败时回滚，避免半途丢配置
            val prevProviders = Prefs.providers()
            val prevActive = Prefs.activeId()
            val prevPhrases = Prefs.phrasesRaw
            val prevAk = Prefs.handwritingAk
            val prevSk = Prefs.handwritingSk
            val prevCand = CandidateMemory.exportRaw()
            val prevPred = PredictMemory.exportRaw()
            var done = false
            try {
                Prefs.saveProviders(providers)
                if (active.isNotEmpty()) Prefs.setActiveId(active)
                Prefs.phrasesRaw = phrases
                Prefs.handwritingAk = cfg.optString("handwritingAk", "")
                Prefs.handwritingSk = cfg.optString("handwritingSk", "")
                CandidateMemory.importRaw(candidateRaw)
                PredictMemory.importRaw(predictRaw)
                done = true
            } finally {
                if (!done) {
                    runCatching {
                        Prefs.saveProviders(prevProviders)
                        if (prevActive.isNotEmpty()) Prefs.setActiveId(prevActive)
                        Prefs.phrasesRaw = prevPhrases
                        Prefs.handwritingAk = prevAk
                        Prefs.handwritingSk = prevSk
                        CandidateMemory.importRaw(prevCand)
                        PredictMemory.importRaw(prevPred)
                    }
                }
            }
            null
        } catch (e: AEADBadTagException) {
            "密码错误或备份已损坏，请检查后重试"
        } catch (e: Exception) {
            Diag.e("backup import failed", e)
            "导入失败：${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** 加解密细节（PBKDF2 + AES/GCM + Base64）见 [BackupCrypto]，这里只管数据搬运。 */
}
