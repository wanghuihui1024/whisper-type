package com.aiime.keyboard.data

import android.content.Context
import android.content.SharedPreferences

/** 本地调用统计（无公开余额接口的服务，用它展示“账号用量”） */
object UsageStats {

    private lateinit var sp: SharedPreferences

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = context.applicationContext.getSharedPreferences("aiime_usage", Context.MODE_PRIVATE)
    }

    fun record(providerId: String, tokens: Int = 0) {
        val calls = calls(providerId) + 1
        sp.edit()
            .putInt("calls_$providerId", calls)
            .putLong("last_$providerId", System.currentTimeMillis())
            .putInt("tokens_$providerId", tokens(providerId) + tokens)
            .apply()
    }

    fun calls(providerId: String): Int = sp.getInt("calls_$providerId", 0)

    fun tokens(providerId: String): Int = sp.getInt("tokens_$providerId", 0)

    fun lastUsed(providerId: String): Long = sp.getLong("last_$providerId", 0L)
}
