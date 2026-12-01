package com.aiime.keyboard

import android.util.Log

/**
 * 调试日志统一出口，tag = AiIme。
 * adb logcat -s AiIme
 * release 包自动静默（BuildConfig.DEBUG = false）。
 *
 * 用 INFO 而不是 DEBUG：魅族 Flyme 等国产 ROM 会丢弃第三方应用的 Log.d，
 * 打 d 级在真机上等于没日志。
 */
object Diag {

    private const val TAG = "AiIme"

    fun d(message: String) {
        if (BuildConfig.DEBUG) Log.i(TAG, message)
    }

    fun e(message: String, throwable: Throwable? = null) {
        if (BuildConfig.DEBUG) Log.e(TAG, message, throwable)
    }
}
