package com.aiime.keyboard.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.aiime.keyboard.R
import com.aiime.keyboard.data.Prefs

/**
 * 按键反馈：按键音 + 震动，声音大小和震动强弱都由用户调。
 *
 * 声音走自己的 SoundPool（不依赖系统「触摸提示音」开关），
 * 因为 playSoundEffect 只能给系统内置音效、且音量在部分 ROM 上被忽略，
 * 做不到「同一个音可强可弱」。
 * 震动走 Vibrator 的单次波形，靠 amplitude（1..255）控强弱；设备不支持振幅时退化成时长差异。
 */
object KeyFeedback {

    private var soundPool: SoundPool? = null
    private var clickSample = 0
    private var vibrator: Vibrator? = null
    private var initialized = false
    private var lastSoundAt = 0L

    /** 声音满音量对应的音效资源自身幅度已经压过，这里只做 0..1 的线性刻度 */
    private fun init(context: Context) {
        if (initialized) return
        initialized = true
        val app = context.applicationContext

        runCatching {
            val pool = SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .build()
            pool.setOnLoadCompleteListener { p, sampleId, status ->
                if (status == 0) clickSample = sampleId
            }
            clickSample = pool.load(app, R.raw.key_click, 1)
            soundPool = pool
        }

        runCatching {
            vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                    ?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        }
    }

    /** 设备是否有振动马达；没有的话设置页里那条滑条怎么拖都不会有感觉。 */
    fun hasVibrator(context: Context): Boolean {
        init(context)
        return runCatching { vibrator?.hasVibrator() == true }.getOrDefault(false)
    }

    /** 整键反馈：按用户设置决定响不响、抖不抖。 */
    fun tap(context: Context) {
        init(context)
        if (Prefs.keySoundEnabled) playSound(context)
        if (Prefs.keyHapticEnabled) vibrate(context)
    }

    fun playSound(context: Context) {
        init(context)
        val pool = soundPool ?: return
        val sample = clickSample
        if (sample == 0) return
        val volume = Prefs.keySoundVolume / 100f
        if (volume <= 0f) return
        // 拖设置里的滑条会连续回调，40ms 内不重复播，避免叠成一片噪音
        val now = System.currentTimeMillis()
        if (now - lastSoundAt < 40) return
        lastSoundAt = now
        runCatching { pool.play(sample, volume, volume, 1, 0, 1f) }
    }

    fun vibrate(context: Context) {
        init(context)
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        val strength = Prefs.keyHapticStrength.coerceIn(0, 100)
        // 时长 8..25ms、振幅 1..255：不支持振幅控制的设备只能靠时长表现出差别
        val duration = 8L + (strength * 17L / 100L)
        runCatching {
            if (v.hasAmplitudeControl()) {
                val amplitude = (strength * 255 / 100).coerceIn(1, 255)
                v.vibrate(VibrationEffect.createOneShot(duration, amplitude))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(duration)
            }
        }
    }
}
