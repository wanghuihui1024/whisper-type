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

    private companion object {
        const val SAMPLE_RATE = 16000
        const val MAX_SECONDS = 30
    }

    private var record: AudioRecord? = null
    private var worker: Thread? = null
    private var stopped = true
    private val pcm = ByteArrayOutputStream()
    private var startedAt = 0L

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
                    if (elapsedMs >= MAX_SECONDS * 1000L) break
                } else if (n < 0) {
                    break
                }
            }
        }
        return true
    }

    /** 停止录音并返回 WAV 字节；没有有效音频时返回 null。 */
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
        // 少于 0.3 秒基本是误触
        if (data.size < SAMPLE_RATE / 10 * 2) return null
        return wrapWav(data)
    }

    fun cancel() {
        stopped = true
        worker = null
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
        pcm.reset()
        startedAt = 0
    }

    private fun wrapWav(pcmData: ByteArray): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = SAMPLE_RATE * channels * bitsPerSample / 8
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcmData.size)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)                                   // fmt chunk size
            putShort(1)                                  // PCM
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
