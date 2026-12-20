package com.aiime.keyboard.ai

import android.content.Context
import com.aiime.keyboard.Diag
import com.aiime.keyboard.data.Prefs
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.math.sqrt

/**
 * 离线语音转文字（对标 GitHub handy 的本地路线，模型换成中文原生的一家）。
 *
 * 用 sherpa-onnx 的 SenseVoice-small int8：单文件约 228MB，中文/英文/日文/韩文/粤语都能识别，
 * 中文输出简体并自带标点，短句准确率明显高于 Whisper base，且非自回归解码更快。
 *
 * 为什么不用 Whisper：base int8 中文短句错字多，中文一律输出繁体，
 * 分段边界上的静音还会被「脑补」出 `1/2"`、`[Music]` 这类幻觉 token，
 * 这些是模型本身的毛病，靠后处理堵不干净（见 commit 前的实测记录）。
 *
 * 模型不进 APK，第一次用时下载到应用私有目录，之后完全离线，录音不上传。
 * 识别链路仍是 VoiceRecorder 的 16kHz/16bit PCM → 按停顿切段 → 逐段转写。
 *
 * OfflineRecognizer 有内部状态，不能并发解码，transcribe 用 @Synchronized 串行化；
 * 模型文件变更/语言切换会重建识别器。
 */
object OfflineAsr {

    private data class ModelFile(
        val name: String,
        val size: Long,
        val sha256: String = ""
    )

    /** 镜像站：huggingface.co 在国内常连不上，hf-mirror 走同一份文件 */
    private const val BASE_URL =
        "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main"

    private val FILES = listOf(
        ModelFile(
            "model.int8.onnx", 239_233_841L,
            "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"
        ),
        ModelFile(
            "tokens.txt", 315_894L,
            "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"
        )
    )

    /** 约 228MiB，设置页展示用 */
    const val DOWNLOAD_SIZE_MB = 230

    /** 上一版 Whisper 模型目录，换模型后清掉腾出 160MB */
    private fun legacyModelDirs(context: Context): List<File> =
        listOf(File(context.filesDir, "offline-asr/whisper-base"))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var downloadJob: Job? = null

    /** 下载进度回调：(0~100, 当前文件名)；由设置页注册，UI 线程更新 */
    @Volatile
    var onProgress: ((Int, String) -> Unit)? = null

    /** 下载结果回调：成功/失败/取消都会回调一次，方便页面重绘 */
    @Volatile
    var onFinished: ((Boolean, String) -> Unit)? = null

    @Volatile
    var downloading: Boolean = false
        private set

    private var recognizer: OfflineRecognizer? = null
    private var recognizerLang: String? = null

    fun modelDir(context: Context): File =
        File(context.filesDir, "offline-asr/sense-voice")

    /** 三个文件都在且大小对得上才认为可用（大小校验比每次算 SHA-256 快得多） */
    fun isReady(context: Context): Boolean {
        val dir = modelDir(context)
        return FILES.all { f ->
            File(dir, f.name).let { it.exists() && it.length() == f.size }
        }
    }

    fun isDownloading(): Boolean = downloadJob?.isActive == true

    /**
     * 下载/补齐模型。支持断点续传（.part 文件保留），下载完校验大小和 SHA-256。
     * 用 App context，离开设置页也不会被 Activity 生命周期打断。
     */
    fun download(context: Context) {
        if (downloadJob?.isActive == true) return
        val app = context.applicationContext
        downloading = true
        downloadJob = scope.launch(Dispatchers.IO) {
            var ok = false
            var message = ""
            try {
                val dir = modelDir(app)
                dir.mkdirs()
                FILES.forEachIndexed { index, spec ->
                    downloadOne(dir, spec, index)
                }
                // 模型换过，旧目录留着白占 160MB
                legacyModelDirs(app).forEach { runCatching { it.deleteRecursively() } }
                ok = true
                Diag.d("offline asr: model ready at ${dir.path}")
            } catch (e: Exception) {
                message = when (e) {
                    is IOException -> "下载失败：${e.message ?: "网络中断"}"
                    else -> e.message ?: "模型下载失败"
                }
                Diag.e("offline asr download failed: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                downloading = false
                onProgress?.invoke(if (ok) 100 else -1, "")
                onFinished?.invoke(ok, message)
            }
        }
    }

    private fun downloadOne(dir: File, spec: ModelFile, index: Int) {
        val target = File(dir, spec.name)
        if (target.exists() && target.length() == spec.size && sha256Matches(target, spec.sha256)) {
            onProgress?.invoke(100, spec.name)
            return
        }
        val tmp = File(dir, spec.name + ".part")
        val resumeFrom = if (tmp.exists() && tmp.length() in 1 until spec.size && !sha256Matches(target, spec.sha256)) {
            tmp.length()
        } else {
            if (tmp.exists()) tmp.delete()
            0L
        }
        val conn = URL("$BASE_URL/${spec.name}").openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        if (resumeFrom > 0) conn.setRequestProperty("Range", "bytes=$resumeFrom-")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code（${spec.name}）")
            val append = resumeFrom > 0 && code == 206
            var written = if (append) resumeFrom else 0L
            var lastPercent = -1
            conn.inputStream.use { input ->
                FileOutputStream(tmp, append).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        // 三个文件总进度：前面的文件已占满，当前文件按比例折算
                        val percent = ((index + written.toFloat() / spec.size) * 100 / FILES.size).toInt()
                            .coerceIn(0, 99)
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress?.invoke(percent, spec.name)
                        }
                    }
                }
            }
            if (written != spec.size || !sha256Matches(tmp, spec.sha256)) {
                throw IOException("${spec.name} 校验不通过，已删除，请重试")
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            // 保留 .part 以便下次续传；只有校验失败才删掉重来
            if (e is IOException && e.message?.contains("校验") == true) tmp.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    private fun sha256Matches(file: File, expected: String): Boolean {
        if (expected.isBlank() || !file.exists()) return false
        val actual = MessageDigest.getInstance("SHA-256").let { md ->
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }
        return actual.equals(expected, ignoreCase = true)
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        downloading = false
    }

    /** 删除模型：只在设置页主动点「删除」时调用，目录是应用私有的 */
    @Synchronized
    fun delete(context: Context) {
        release()
        modelDir(context).deleteRecursively()
        legacyModelDirs(context).forEach { it.deleteRecursively() }
    }

    /** SenseVoice 支持 zh/en/ja/ko/yue，其余一律交给模型自己判断 */
    private fun languageOf(pref: String): String = when (pref) {
        "zh", "en", "ja", "ko", "yue" -> pref
        else -> "auto"
    }

    /**
     * 转写一段 16kHz / 16bit / 单声道 PCM。耗时操作，调用方须在 Dispatchers.IO。
     *
     * 静音段直接返回空串：Whisper 对纯静音容易「脑补」出一句不存在的文字，
     * handy 用 Silero VAD 挡这一层，这里用 RMS 门限做等价的轻量处理。
     * SenseVoice 本身不怎么会幻觉，这道门限仍留着，省掉无意义的解码。
     */
    @Synchronized
    fun transcribe(context: Context, pcm: ByteArray): String {
        if (!isReady(context)) {
            throw AiException("离线语音模型未下载，请到设置 → 语音输入下载")
        }
        if (pcm.size < 640) return ""
        val samples = FloatArray(pcm.size / 2) { i ->
            val v = (pcm[i * 2].toInt() and 0xFF) or ((pcm[i * 2 + 1].toInt() and 0xFF) shl 8)
            v.toShort().toFloat() / 32768f
        }
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s
        val rms = sqrt(sum / samples.size).toFloat()
        if (rms < 1.2e-4f) return ""
        normalizeLoudness(samples)
        val audio = trimSilence(samples)

        val lang = languageOf(Prefs.voiceLanguage)
        if (recognizer == null || recognizerLang != lang) {
            runCatching { recognizer?.release() }
            recognizer = null
            val dir = modelDir(context)
            val feat = FeatureConfig(sampleRate = 16000, featureDim = 80)
            if (!File(dir, FILES[0].name).exists()) {
                throw AiException("离线语音模型未下载，请到设置 → 语音输入下载")
            }
            val sense = OfflineSenseVoiceModelConfig(
                model = File(dir, FILES[0].name).absolutePath,
                language = lang,
                // 打开标点与数字规整：输出带「，。」，中文用简体
                useInverseTextNormalization = true
            )
            val model = OfflineModelConfig(
                senseVoice = sense,
                tokens = File(dir, FILES[1].name).absolutePath,
                numThreads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            )
            // 不传 AssetManager：模型在 filesDir 下是绝对路径，只有 newFromFile
            // 这条路径能直接读；传 assets 会走 newFromAsset，按资源名找文件必失败。
            recognizer = OfflineRecognizer(
                config = OfflineRecognizerConfig(featConfig = feat, modelConfig = model)
            )
            recognizerLang = lang
        }
        val rec = recognizer ?: throw AiException("离线识别引擎初始化失败")
        val stream = rec.createStream()
        try {
            // 第二个参数是采样率，不是样本数：传和录音一致的 16k。
            // 传 samples.size（几万）会让 sherpa 当成超高频音频重采样，声音糊成噪音，
            // 只会吐出 "A-A-A-" 这类幻觉。
            stream.acceptWaveform(audio, 16000)
            val t0 = System.currentTimeMillis()
            rec.decode(stream)
            val text = rec.getResult(stream).text.trim()
            Diag.d("offline asr ${audio.size / 32}ms audio -> ${System.currentTimeMillis() - t0}ms decode")
            return text
        } catch (e: Throwable) {
            // JNI 抛出的 UnsatisfiedLinkError / RuntimeException 都收在这里，别让键盘崩掉
            Diag.e("offline asr decode failed: ${e.javaClass.simpleName}: ${e.message}")
            throw AiException("离线识别失败：${e.message ?: "模型加载异常"}")
        } finally {
            runCatching { stream.release() }
        }
    }

    @Synchronized
    fun release() {
        runCatching { recognizer?.release() }
        recognizer = null
        recognizerLang = null
    }

    /**
     * 响度归一化：手机麦克风增益差异很大，小声说话时模型容易吞字。
     * 峰值低于 0.5 就线性放大到 0.5（最多 6 倍），只放大不衰减，不会削波。
     */
    private fun normalizeLoudness(samples: FloatArray) {
        var peak = 0f
        for (s in samples) {
            val a = if (s < 0f) -s else s
            if (a > peak) peak = a
        }
        if (peak <= 1e-4f) return
        val gain = (0.5f / peak).coerceIn(1f, 6f)
        if (gain <= 1.05f) return
        for (i in samples.indices) {
            val v = samples[i] * gain
            samples[i] = if (v > 1f) 1f else if (v < -1f) -1f else v
        }
    }

    /** 裁掉首尾静音（各留 50ms 余量）：省解码时间，也少给模型一点静音噪声 */
    private fun trimSilence(samples: FloatArray, threshold: Float = 0.004f): FloatArray {
        val margin = 800 // 50ms @16k
        var first = -1
        var last = -1
        for (i in samples.indices) {
            val a = if (samples[i] < 0f) -samples[i] else samples[i]
            if (a >= threshold) {
                if (first < 0) first = i
                last = i
            }
        }
        if (first < 0 || last < 0) return samples
        val from = (first - margin).coerceAtLeast(0)
        val to = (last + margin).coerceAtMost(samples.size - 1)
        if (to - from + 1 < samples.size * 9 / 10) {
            return samples.copyOfRange(from, to + 1)
        }
        return samples
    }
}
