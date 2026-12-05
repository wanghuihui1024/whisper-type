package com.aiime.keyboard.ai

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.aiime.keyboard.Diag
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * 极简录音器：16kHz / 16bit / 单声道 PCM，停止时补 WAV 头。
 *
 * 智谱 ASR 只收 wav/mp3、≤30 秒、≤25MB；16k 单声道 30 秒约 960KB，安全。
 * 用 AudioRecord 而不是 MediaRecorder，是为了直接拿到 PCM 方便自己封 WAV。
 */
class VoiceRecorder {

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val MAX_SECONDS = 30

        /** 低于这个峰值就认为整段没人说话，不必送去识别（省接口调用也省钱） */
        private const val SILENT_PEAK = 0.015f

        /** 给裸 PCM 加 44 字节 WAV 头 */
        fun toWav(pcmData: ByteArray): ByteArray {
            val channels = 1
            val bitsPerSample = 16
            val byteRate = SAMPLE_RATE * channels * bitsPerSample / 8
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(36 + pcmData.size)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1)
                putShort(channels.toShort())
                putInt(SAMPLE_RATE)
                putInt(byteRate)
                putShort((channels * bitsPerSample / 8).toShort())
                putShort(bitsPerSample.toShort())
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(pcmData.size)
            }.array()

            return ByteArrayOutputStream(header.size + pcmData.size).apply {
                write(header)
                write(pcmData)
            }.toByteArray()
        }
    }

    private var record: AudioRecord? = null
    private var worker: Thread? = null
    private var stopped = true
    private val pcm = ByteArrayOutputStream()
    private var startedAt = 0L

    /** 当前累计但还没被取走的音频（分段识别时按段取走） */
    private val lock = Any()

    /** 当前这一段里的峰值音量；取走/丢弃后清零，用来识别「整段都是静音」 */
    private var chunkPeak = 0f

    /** 最近一帧的音量（0f~1f），用于判断说话还是停顿 */
    @Volatile
    var level: Float = 0f
        private set

    val isRecording: Boolean get() = !stopped

    /** 已录制毫秒数，用于 UI 显示或超时判断 */
    val elapsedMs: Long get() = if (startedAt == 0L) 0 else System.currentTimeMillis() - startedAt

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!stopped) return true
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return false
        val bufferSize = minBuf * 4

        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        }.getOrNull() ?: return false

        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return false
        }

        pcm.reset()
        stopped = false
        startedAt = System.currentTimeMillis()
        record = rec
        runCatching { rec.startRecording() }.onFailure {
            Diag.e("recorder start failed", it)
            stopped = true
            rec.release()
            record = null
            return false
        }

        worker = thread(name = "voice-recorder", isDaemon = true) {
            val buf = ByteArray(bufferSize)
            while (!stopped) {
                val n = runCatching { rec.read(buf, 0, buf.size) }.getOrDefault(-1)
                if (n > 0) {
                    pcm.write(buf, 0, n)
                    level = rms(buf, n)
                    synchronized(lock) {
                        if (level > chunkPeak) chunkPeak = level
                    }
                } else if (n < 0) {
                    break
                }
                if (elapsedMs >= MAX_SECONDS * 1000L) break
            }
        }
        return true
    }

    /** 停止录音并返回剩余裸 PCM；没有有效音频时返回 null。 */
    fun stop(): ByteArray? {
        if (stopped) return null
        stopped = true
        runCatching { worker?.join(800) }
        worker = null
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
        startedAt = 0

        val data = pcm.toByteArray()
        pcm.reset()
        val peak = synchronized(lock) { chunkPeak.also { chunkPeak = 0f } }
        // 少于 0.3 秒基本是误触
        if (data.size < SAMPLE_RATE / 10 * 2) return null
        // 整段都没人说话（说完后的空录）：不发识别，避免返回空结果又触发错误提示
        if (peak < SILENT_PEAK) {
            Diag.d("recorder: drop silent tail, peak=$peak")
            return null
        }
        return data
    }

    /**
     * 取走当前累积的 PCM 并清空，用于分段识别。
     * 少于 0.25 秒返回 null，避免把噪声当语音传上去。
     */
    fun takeChunk(): ByteArray? {
        synchronized(lock) {
            val peak = chunkPeak
            chunkPeak = 0f
            if (pcm.size() < SAMPLE_RATE / 4 * 2) {
                pcm.reset()
                return null
            }
            if (peak < SILENT_PEAK) {
                pcm.reset()
                return null
            }
            val bytes = pcm.toByteArray()
            pcm.reset()
            return bytes
        }
    }

    private fun rms(buf: ByteArray, len: Int): Float {
        var sum = 0.0
        var i = 0
        while (i + 1 < len) {
            val sample = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort()
            val v = sample.toDouble()
            sum += v * v
            i += 2
        }
        val count = (len / 2).coerceAtLeast(1)
        return (Math.sqrt(sum / count) / 32768.0).toFloat()
    }

    fun cancel() {
        stopped = true
        worker = null
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
        pcm.reset()
        synchronized(lock) { chunkPeak = 0f }
        startedAt = 0
    }

}
