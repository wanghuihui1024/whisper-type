package com.aiime.keyboard.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.aiime.keyboard.Diag

/**
 * 加密 SharedPreferences 工厂：优先 Keystore 加密（AES256-SIV key + AES256-GCM value）。
 *
 * 用于存放账号 API Key、候选/联想学习数据等敏感信息，避免明文落盘。
 * 个别 ROM 的 Keystore 初始化可能失败，此时返回 null，调用方回退明文，保证功能不受影响。
 * 同名字段采用「加密文件（_enc 后缀）+ 明文旧文件迁移」策略，迁移成功后清空明文。
 */
object SecurePrefs {

    @Volatile
    private var cache = HashMap<String, SharedPreferences>()

    /** Keystore 主密钥别名：创建一次后复用，避免每次都走 getOrCreate 的 Keystore 读写 */
    @Volatile
    private var masterKeyAlias: String? = null

    /** 打开（或复用）一个加密偏好文件；加密不可用时返回 null。 */
    fun open(context: Context, name: String): SharedPreferences? {
        cache[name]?.let { return it }
        val app = context.applicationContext
        val result = runCatching {
            val alias = masterKeyAlias ?: MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC).also {
                masterKeyAlias = it
            }
            // 注意：security-crypto 1.0.0 的 create 参数顺序是 (fileName, masterKeyAlias, context, ...)
            EncryptedSharedPreferences.create(
                name,
                alias,
                app,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }.onFailure { Diag.e("SecurePrefs: keystore unavailable for $name -> ${it.message}") }
            .getOrNull()
        if (result != null) cache[name] = result
        return result
    }

    /**
     * 一次性迁移：把旧明文文件 [legacyName] 的数据搬进加密文件 [enc]（仅当加密文件还是空的）。
     * 迁移成功后清空明文文件；失败不动明文，下次启动再试。
     */
    fun migrate(app: Context, enc: SharedPreferences, legacyName: String) {
        val legacy = app.getSharedPreferences(legacyName, Context.MODE_PRIVATE)
        if (enc.all.isNotEmpty() || legacy.all.isEmpty()) return
        val ok = runCatching {
            val ed = enc.edit()
            legacy.all.forEach { (k, v) ->
                when (v) {
                    is String -> ed.putString(k, v)
                    is Int -> ed.putInt(k, v)
                    is Long -> ed.putLong(k, v)
                    is Boolean -> ed.putBoolean(k, v)
                    is Float -> ed.putFloat(k, v)
                    is Set<*> -> @Suppress("UNCHECKED_CAST") ed.putStringSet(k, v as Set<String>)
                }
            }
            ed.commit()
        }.getOrDefault(false)
        if (ok) {
            legacy.edit().clear().commit()
            Diag.d("SecurePrefs: migrated $legacyName to encrypted storage")
        }
    }

    /** 打开加密存储；失败时回退明文同名文件，并尝试从 _enc 读取失败场景下的数据。 */
    fun openWithFallback(context: Context, name: String, legacyName: String): SharedPreferences {
        val app = context.applicationContext
        val enc = open(app, name)
        if (enc != null) {
            migrate(app, enc, legacyName)
            return enc
        }
        return app.getSharedPreferences(legacyName, Context.MODE_PRIVATE)
    }
}
