package com.aiime.keyboard

import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 调试日志统一出口，tag = AiIme。
 * adb logcat -s AiIme
 * release 包自动静默（BuildConfig.DEBUG = false）。
 *
 * 用 INFO 而不是 DEBUG：魅族 Flyme 等国产 ROM 会丢弃第三方应用的 Log.d，
 * 打 d 级在真机上等于没日志。
 *
 * 除了 logcat，debug 包还会把同样的内容追加到 filesDir/diag.log：
 * Flyme 连 Log.i 都会整段吞掉，真机上只剩这一条路能复盘。
 * adb shell run-as com.aiime.keyboard cat files/diag.log
 */
object Diag {

    private const val TAG = "AiIme"

    private var dir: File? = null
    private val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** 由服务启动时调用一次；不调用就只走 logcat。 */
    fun init(filesDir: File) {
        dir = filesDir
        // 每次进程启动重开一份，避免日志无限增长
        runCatching { File(filesDir, "diag.log").writeText("") }
    }

    fun d(message: String) {
        if (!BuildConfig.DEBUG) return
        Log.i(TAG, message)
        toFile(message)
    }

    fun e(message: String, throwable: Throwable? = null) {
        if (!BuildConfig.DEBUG) return
        Log.e(TAG, message, throwable)
        toFile("E $message" + (throwable?.let { "\n" + Log.getStackTraceString(it) } ?: ""))
    }

    private fun toFile(message: String) {
        val f = dir ?: return
        runCatching {
            File(f, "diag.log").appendText("${stamp.format(Date())} $message\n")
        }
    }
}