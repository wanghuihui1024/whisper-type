package com.aiime.keyboard

import android.util.Log

/**
 * 调试日志统一出口，tag = AiIme。
 * adb logcat -s AiIme
 * release 包自动静默（BuildConfig.DEBUG = false）。
 */
object Diag {

    private const val TAG = "AiIme"

    fun d(message: String) {
        if (BuildConfig.DEBUG) Log.d(TAG, message)
    }

    fun e(message: String, throwable: Throwable? = null) {
        if (BuildConfig.DEBUG) Log.e(TAG, message, throwable)
    }
}
