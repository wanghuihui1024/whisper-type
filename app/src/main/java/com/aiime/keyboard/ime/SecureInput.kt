package com.aiime.keyboard.ime

import android.text.InputType

/**
 * 安全输入判定：密码类输入框，或银行/支付等敏感应用内的输入框。
 *
 * 抽成不依赖 EditorInfo / Service 实例的纯函数，一是让键盘服务只做一次委托，
 * 二是让 inputType 的各种组合能在单元测试里直接覆盖（这是隐私边界，回归代价高）。
 */
object SecureInput {

    /** 触发安全输入模式的敏感应用精确包名；子串规则见 [isSensitiveApp]。 */
    private val SENSITIVE_PACKAGES = setOf(
        "com.eg.android.alipaygphone",         // 支付宝
        "com.unionpay",                       // 云闪付
        "com.cmbchina.ccd.pluto.cmbactivity", // 招商银行
        "com.icbc",                           // 工商银行
        "com.chinamworld.bocmbci",            // 中国银行
        "com.android.bankabc",                // 农业银行
        "com.bankcomm.bankcomm",              // 交通银行
        "com.mybank.android.phone",           // 网商银行
        "com.pingan.paces",                   // 平安口袋银行
        "com.duxiaoman.financial"             // 度小满
    )

    /** 精确名单 + 子串兜底：拦不住的新银行也能靠包名里的 bank/unionpay/pay 命中。 */
    fun isSensitiveApp(pkg: String): Boolean {
        val lower = pkg.lowercase()
        if (SENSITIVE_PACKAGES.contains(lower)) return true
        return lower.contains(".bank") || lower.contains("unionpay") || lower.contains("alipay")
    }

    /**
     * @param inputType   当前输入框的 EditorInfo.inputType
     * @param packageName 宿主应用包名（可为空：部分系统输入框不给包名）
     */
    fun isSecure(inputType: Int, packageName: String?): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val passwordLike =
            (cls == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                )) ||
                (cls == InputType.TYPE_CLASS_NUMBER &&
                    variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        if (passwordLike) return true
        return isSensitiveApp(packageName.orEmpty())
    }
}
