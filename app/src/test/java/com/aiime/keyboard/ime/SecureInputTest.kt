package com.aiime.keyboard.ime

import android.text.InputType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 安全输入判定矩阵。
 * 这条边界一旦放宽（比如漏判 WEB_PASSWORD），密码框里就会重新开始读屏、存剪贴板，
 * 所以每种 inputType 都单独钉一个用例。
 */
class SecureInputTest {

    private fun text(variation: Int) = InputType.TYPE_CLASS_TEXT or variation
    private fun number(variation: Int) = InputType.TYPE_CLASS_NUMBER or variation

    @Test
    fun `普通文本框不进入安全输入`() {
        assertFalse(
            SecureInput.isSecure(
                text(InputType.TYPE_TEXT_VARIATION_NORMAL),
                "com.tencent.mm"
            )
        )
    }

    @Test
    fun `多行聊天输入框不进入安全输入`() {
        val multiLine = text(InputType.TYPE_TEXT_VARIATION_NORMAL) or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        assertFalse(SecureInput.isSecure(multiLine, "com.tencent.mm"))
    }

    @Test
    fun `三种文本密码框都进入安全输入`() {
        listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        ).forEach { v ->
            assertTrue("variation=$v", SecureInput.isSecure(text(v), "com.example.app"))
        }
    }

    @Test
    fun `数字密码框进入安全输入而数字普通框不进入`() {
        assertTrue(SecureInput.isSecure(number(InputType.TYPE_NUMBER_VARIATION_PASSWORD), ""))
        assertFalse(SecureInput.isSecure(number(InputType.TYPE_NUMBER_VARIATION_NORMAL), ""))
    }

    @Test
    fun `敏感应用包名不区分大小写命中精确名单`() {
        // 旧实现把大写包名放进名单再用 lowercase 去查，招行的驼峰包名永远匹配不到；
        // 这里同时钉住精确名单和大小写两条路径。
        assertTrue(SecureInput.isSecure(text(InputType.TYPE_TEXT_VARIATION_NORMAL), "com.cmbchina.ccd.pluto.cmbActivity"))
        assertTrue(SecureInput.isSecure(text(InputType.TYPE_TEXT_VARIATION_NORMAL), "COM.ICBC"))
    }

    @Test
    fun `支付宝与银行子串也能兜住未收录的包名`() {
        listOf(
            "com.eg.android.AlipayGphone",
            "com.bankofchina.mobile",
            "com.example.unionpay.wallet"
        ).forEach { pkg ->
            assertTrue(pkg, SecureInput.isSecure(text(InputType.TYPE_TEXT_VARIATION_NORMAL), pkg))
        }
    }

    @Test
    fun `包名缺失时只看输入框类型`() {
        assertFalse(SecureInput.isSecure(text(InputType.TYPE_TEXT_VARIATION_NORMAL), null))
        assertTrue(SecureInput.isSecure(text(InputType.TYPE_TEXT_VARIATION_PASSWORD), null))
        assertTrue(SecureInput.isSecure(text(InputType.TYPE_TEXT_VARIATION_PASSWORD), ""))
    }

    @Test
    fun `空包名和普通包名不会被误判为敏感应用`() {
        assertFalse(SecureInput.isSensitiveApp(""))
        assertFalse(SecureInput.isSensitiveApp("com.tencent.mobileqq"))
    }
}
