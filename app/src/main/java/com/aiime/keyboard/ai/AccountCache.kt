package com.aiime.keyboard.ai

import com.aiime.keyboard.data.AccountInfo

/** 账号信息短时缓存，避免每次弹出键盘都请求一次余额接口。 */
object AccountCache {

    private const val TTL = 5 * 60 * 1000L
    private val map = HashMap<String, Pair<AccountInfo, Long>>()

    fun get(providerId: String): AccountInfo? {
        val entry = map[providerId] ?: return null
        if (System.currentTimeMillis() - entry.second > TTL) {
            map.remove(providerId)
            return null
        }
        return entry.first
    }

    fun put(providerId: String, info: AccountInfo) {
        map[providerId] = info to System.currentTimeMillis()
    }

    fun invalidate(providerId: String) {
        map.remove(providerId)
    }
}
