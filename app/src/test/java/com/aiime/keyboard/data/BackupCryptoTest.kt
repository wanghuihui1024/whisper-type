package com.aiime.keyboard.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException

/**
 * 备份信封：密码派生 + AES/GCM + Base64。
 * 「密码打错」「文本被截断」「内容被改过」这三类事故只在换机当天暴露，
 * 一旦静默放行就是用户的配置全丢，所以错误路径必须钉死。
 */
class BackupCryptoTest {

    private val plain = """{"v":1,"cfg":{"phrases":"你好|在的"}}""".toByteArray(Charsets.UTF_8)

    @Test
    fun `同一密码可以还原原文`() {
        val text = BackupCrypto.encode(plain, "abc123456")
        assertArrayEquals(plain, BackupCrypto.decode(text, "abc123456"))
    }

    @Test
    fun `每次导出密文都不同（salt 与 iv 随机）`() {
        val a = BackupCrypto.encode(plain, "abc123456")
        val b = BackupCrypto.encode(plain, "abc123456")
        assertNotEquals(a, b)
        assertArrayEquals(plain, BackupCrypto.decode(a, "abc123456"))
        assertArrayEquals(plain, BackupCrypto.decode(b, "abc123456"))
    }

    @Test(expected = AEADBadTagException::class)
    fun `密码错误必须报错而不是返回乱码`() {
        val text = BackupCrypto.encode(plain, "abc123456")
        BackupCrypto.decode(text, "abc123457")
    }

    @Test(expected = AEADBadTagException::class)
    fun `密文被改动必须报错`() {
        val bytes = BackupCrypto.seal(plain, "abc123456")
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x01).toByte()
        BackupCrypto.open(bytes, "abc123456")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `截断到只剩头部时明确拒绝`() {
        val bytes = BackupCrypto.seal(plain, "abc123456")
        BackupCrypto.open(bytes.copyOfRange(0, 20), "abc123456")
    }

    @Test
    fun `复制粘贴带进来的换行不影响导入`() {
        val text = BackupCrypto.encode(plain, "abc123456")
        val wrapped = text.chunked(40).joinToString("\r\n")
        assertArrayEquals(plain, BackupCrypto.decode(wrapped, "abc123456"))
    }

    @Test
    fun `长内容也不会被 Base64 编码成多行`() {
        val big = "很长的短语".repeat(500).toByteArray(Charsets.UTF_8)
        val text = BackupCrypto.encode(big, "abc123456")
        assertTrue("导出文本不应含换行", text.none { it == '\n' || it == '\r' })
        assertArrayEquals(big, BackupCrypto.decode(text, "abc123456"))
    }

    @Test
    fun `中文密码同样可用`() {
        val text = BackupCrypto.encode(plain, "轻语备份密码")
        assertEquals(
            String(plain, Charsets.UTF_8),
            String(BackupCrypto.decode(text, "轻语备份密码"), Charsets.UTF_8)
        )
    }
}
