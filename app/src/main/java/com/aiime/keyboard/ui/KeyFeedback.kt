package com.aiime.keyboard.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.aiime.keyboard.Diag
import com.aiime.keyboard.data.Prefs

/**
 * 按键反馈：按键音 + 震动，声音大小和震动强弱都由用户调。
 *
 * 声音走自己的 SoundPool（不依赖系统「触摸提示音」开关），
 * 因为 playSoundEffect 只能给系统内置音效、且音量在部分 ROM 上被忽略，
 * 做不到「同一个音可强可弱」。音色有若干种，见 KeySounds.ALL，全部预加载，
 * 切换时无需重新 load。音量按用户滑条线性缩放。
 * 震动走 Vibrator 的单次波形，靠 amplitude（1..255）控强弱；设备不支持振幅时退化成时长差异。
 */
object KeyFeedback {

    private var soundPool: SoundPool? = null
    private val samples = mutableMapOf<String, Int>()
    private val loaded = mutableSetOf<String>()
    private var vibrator: Vibrator? = null
    private var initialized = false
    private var lastSoundAt = 0L
    private val rng = java.util.Random()

    /**
     * 没能立刻播出去、等解码完要补一声的那次按键。
     * SoundPool.load 是异步的：进程刚起来时采样还没解码好，第一个按键会静音，
     * 所以先把参数记下来，onLoadComplete 一响就补播。
     */
    private class Deferred(val styleId: String, val volume: Float, val rate: Float, val at: Long)

    private var deferred: Deferred? = null
    private val failed = mutableSetOf<String>()
    private var readyLogged = false

    /**
     * 预加载：让输入法服务在键盘还没弹出来时就把采样丢进解码队列。
     * 不预热的话第一次按键只负责触发 init，自己听不到声（onLoadComplete 还没回来）。
     */
    fun warmUp(context: Context) {
        init(context)
    }

    /** 声音满音量对应的音效资源自身幅度已经压过，这里只做 0..1 的线性刻度 */
    private fun init(context: Context) {
        if (initialized) return
        initialized = true
        val app = context.applicationContext
        val startedAt = System.currentTimeMillis()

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
            val idBySample = mutableMapOf<Int, String>()
            pool.setOnLoadCompleteListener { _, sampleId, status ->
                val id = idBySample.remove(sampleId) ?: return@setOnLoadCompleteListener
                if (status != 0) {
                    failed.add(id)
                    Diag.e("keysound load failed id=$id status=$status")
                    return@setOnLoadCompleteListener
                }
                loaded.add(id)
                if (!readyLogged && loaded.size + failed.size >= KeySounds.ALL.size) {
                    readyLogged = true
                    Diag.d("keysound ready ${loaded.size} in ${System.currentTimeMillis() - startedAt}ms")
                }
                replayDeferred(pool, id)
            }
            KeySounds.ALL.forEach { sound ->
                val sampleId = pool.load(app, sound.rawRes, 1)
                if (sampleId == 0) {
                    // load 直接返回 0 表示这次没排上，onLoadComplete 也不会来
                    failed.add(sound.id)
                    return@forEach
                }
                samples[sound.id] = sampleId
                idBySample[sampleId] = sound.id
            }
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

    /** 正常按键播放：遵守开关，按当前选中的音色。 */
    fun playSound(context: Context) {
        if (!Prefs.keySoundEnabled) return
        emit(context, Prefs.keySoundStyle)
    }

    /**
     * 设置页试听：非法或关着开关也要响，否则用户拖滑条/换音色时听不到效果。
     * 走的是用户当前音量，音色由调用方指定（切换时传新值，不用等 Prefs 落盘后重读）。
     */
    fun preview(context: Context, styleId: String) {
        // preview 直接走 emit，emit 本身不看开关；这里不判断是否启用按键音
        emit(context, styleId)
    }

    private fun emit(context: Context, styleId: String) {
        init(context)
        val sound = KeySounds.find(styleId)
        val id = sound.id
        if (failed.contains(id)) return
        val pool = soundPool ?: return
        val sample = samples[id] ?: return
        var volume = Prefs.keySoundVolume / 100f
        if (volume <= 0f) return
        // 拖设置里的滑条会连续回调，40ms 内不重复播，避免叠成一片噪音
        val now = System.currentTimeMillis()
        if (now - lastSoundAt < 40) return
        lastSoundAt = now
        // 打字机每个字锤的落点、力度都不一样，音高和音量都跟着抖一点，
        // 否则同一个采样反复触发会露出「鼓机」味。其余音色保持原样。
        var rate = 1f
        if (id == KeySounds.TYPEWRITER) {
            rate = 0.94f + rng.nextFloat() * 0.12f
            volume *= 0.90f + rng.nextFloat() * 0.10f
        }
        if (!loaded.contains(id)) {
            // 冷启动时采样还在解码：记下这一次，onLoadComplete 到了立刻补播，
            // 否则「切到轻语后的第一个键没声、第二个才有」。
            deferred = Deferred(id, volume, rate, now)
            return
        }
        runCatching { pool.play(sample, volume, volume, 1, 0, rate) }
    }

    /** 采样解码完成：如果刚才正好有一次没播出去的按键，补上（太旧的不补，免得延迟错位）。 */
    private fun replayDeferred(pool: SoundPool, id: String) {
        val d = deferred ?: return
        if (d.styleId != id) return
        deferred = null
        if (System.currentTimeMillis() - d.at > 500L) return
        val sample = samples[id] ?: return
        runCatching { pool.play(sample, d.volume, d.volume, 1, 0, d.rate) }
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
