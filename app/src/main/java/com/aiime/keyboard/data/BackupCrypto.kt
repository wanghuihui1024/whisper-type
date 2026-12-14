package com.aiime.keyboard.data

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 备份信封的加解密：用户密码经 PBKDF2(120k) 派生 AES-256 密钥，AES/GCM 认证加密。
 * 二进制格式 [0..15]salt [16..27]iv [28..]密文+tag。
 *
 * 特意做成不碰 Android API 的纯 JVM 实现（Base64 用 java.util，minSdk 26 起可用）：
 * 「密码打错 / 备份被截断 / 文本被改过」这三种事故都只在换机那天暴露，
 * 必须能在单元测试里复现，而不是等用户把数据搞丢。
 */
internal object BackupCrypto {

    private const val PBKDF2_ITERATIONS = 120_000
    private const val KEY_LEN_BITS = 256
    private const val GCM_TAG_BITS = 128
    private const val SALT_LEN = 16
    private const val IV_LEN = 12

    /** 导出：返回可直接发给自己的 Base64 文本（不换行，方便整段复制）。 */
    fun encode(plain: ByteArray, password: String): String =
        Base64.getEncoder().encodeToString(seal(plain, password))

    /** 导入：容忍复制粘贴带进来的换行/空格；密码错误或数据损坏会抛 AEADBadTagException。 */
    fun decode(payload: String, password: String): ByteArray =
        open(Base64.getMimeDecoder().decode(payload.trim()), password)

    fun seal(plain: ByteArray, password: String): ByteArray {
        val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        return salt + iv + cipher.doFinal(plain)
    }

    fun open(sealed: ByteArray, password: String): ByteArray {
        require(sealed.size > SALT_LEN + IV_LEN) { "备份数据太短" }
        val salt = sealed.copyOfRange(0, SALT_LEN)
        val iv = sealed.copyOfRange(SALT_LEN, SALT_LEN + IV_LEN)
        val ct = sealed.copyOfRange(SALT_LEN + IV_LEN, sealed.size)
        val key = deriveKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ct)
    }

    private fun deriveKey(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LEN_BITS)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }
}
