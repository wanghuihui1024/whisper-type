package com.aiime.keyboard

import android.os.Bundle
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.aiime.keyboard.rime.RimeEngine

/** 仅 debug 包：一个自动聚焦的输入框，用来手动验证键盘、候选栏与上屏。
 *  可用 `am start -n com.aiime.keyboard/.DebugInputActivity --es schema double_pinyin` 指定方案。 */
class DebugInputActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 3, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "输入法调试页：点下面输入框，用轻语键盘打字"
            textSize = 13f
        })
        val field = EditText(this).apply {
            hint = "在这里输入…"
            setSingleLine(false)
            minLines = 3
            requestFocus()
        }
        root.addView(field, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        setContentView(root)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)

        intent?.getStringExtra("chinese")?.let { v ->
            val on = v == "1" || v == "true"
            com.aiime.keyboard.data.Prefs.chineseMode = on
            RimeEngine.setAscii(!on)
        }

        if (intent?.getStringExtra("open") == "settings") {
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
        }

        intent?.getStringExtra("layout")?.let { l -> com.aiime.keyboard.data.Prefs.keyboardLayout = l }

        intent?.getStringExtra("schema")?.let { id ->
            RimeEngine.prepareAsync(this) { ok ->
                if (ok) {
                    RimeEngine.selectSchema(id)
                    com.aiime.keyboard.Diag.d("debug schema switched to ${RimeEngine.currentSchema()}")
                }
            }
        }

        // 语音识别探针：--es asrprobe 1，用 1 秒静音 WAV 直接打 ASR 接口，验证 Key/余额/网络
        intent?.getStringExtra("asrprobe")?.let {
            RimeEngine.prepareAsync(this) { ok ->
                if (!ok) return@prepareAsync
                Thread {
                    var provider = com.aiime.keyboard.data.Prefs.activeProvider()
                    if (provider == null) {
                        com.aiime.keyboard.Diag.d("asrprobe: no provider")
                        return@Thread
                    }
                    // 可选临时覆盖，用于验证其他服务商而不用改用户配置
                    val oBase = intent.getStringExtra("asrBase")
                    val oKey = intent.getStringExtra("asrKey")
                    val oModel = intent.getStringExtra("asrModel")
                    if (oBase != null || oKey != null || oModel != null) {
                        provider = provider.copy(
                            name = "测试通道",
                            baseUrl = oBase ?: provider.baseUrl,
                            apiKey = oKey ?: provider.apiKey,
                            asrModel = oModel ?: provider.asrModel
                        )
                    }
                    com.aiime.keyboard.Diag.d(
                        "asrprobe: provider=${provider.name} base=${provider.baseUrl} " +
                            "asrModel={'${provider.asrModel}'} keyLen=${provider.apiKey.length}"
                    )
                    val pcm = ByteArray(32000) // 1s 静音，16kHz mono 16bit
                    runCatching {
                        // --es asrFile <绝对路径> 可直接用设备上的真实 WAV 验证识别链路
                        val f = intent.getStringExtra("asrFile")
                        val wav = if (f != null) {
                            java.io.File(f).readBytes()
                        } else {
                            com.aiime.keyboard.ai.VoiceRecorder.toWav(pcm)
                        }
                        com.aiime.keyboard.Diag.d("asrprobe: audio=${wav.size} bytes, file=$f")
                        val text = com.aiime.keyboard.ai.AsrClient.transcribe(provider, wav)
                        com.aiime.keyboard.Diag.d("asrprobe OK: [$text] len=${text.length}")
                    }.onFailure {
                        com.aiime.keyboard.Diag.e("asrprobe FAIL: ${it.message}", it)
                    }
                }.start()
            }
        }
        // 离线语音探针：--es offlineFile /data/local/tmp/test0.wav（16kHz/mono/16bit）
        // 用来在真机上验证 native so 加载 + Whisper 模型解码，不走云端。
        intent?.getStringExtra("offlineFile")?.let { f ->
            Thread {
                runCatching {
                    val wav = java.io.File(f).readBytes()
                    val pcm = if (wav.size > 44 &&
                        wav.copyOfRange(0, 4).toString(Charsets.US_ASCII) == "RIFF"
                    ) wav.copyOfRange(44, wav.size) else wav
                    val text = com.aiime.keyboard.ai.OfflineAsr.transcribe(this, pcm)
                    com.aiime.keyboard.Diag.d("offlineprobe OK: [$text] len=${text.length}")
                }.onFailure {
                    com.aiime.keyboard.Diag.e("offlineprobe FAIL: ${it.message}", it)
                }
            }.start()
        }
        // 热词纠错探针：--es textFix "我明天把充电报带给你" [--es hotWords "充电宝,项目部"]
        // 不传 hotWords 就用打字记忆里的热词，用来验证同音替换有没有过头
        intent?.getStringExtra("textFix")?.let { raw ->
            Thread {
                runCatching {
                    val hw = intent.getStringExtra("hotWords")
                        ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
                        ?: com.aiime.keyboard.data.PredictMemory.hotWords(30, minCount = 2)
                    val fixed = com.aiime.keyboard.ai.VoiceHotWords.correct(this, raw, hw)
                    com.aiime.keyboard.Diag.d("textfix: [$raw] -> [$fixed] hot=$hw")
                }.onFailure {
                    com.aiime.keyboard.Diag.e("textfix FAIL: ${it.message}", it)
                }
            }.start()
        }
        // 引擎级探针：--es probe "ybvi"，把并发到 logcat，用来验证候选与翻页
        // 传逗号分隔可一次跑多组：--es probe "n,ni,nh,nih"
        intent?.getStringExtra("probe")?.let { keys ->
            RimeEngine.prepareAsync(this) { ok ->
                if (!ok) return@prepareAsync
                intent.getStringExtra("schema")?.let { RimeEngine.selectSchema(it) }
                keys.split(',').forEach { code ->
                    RimeEngine.clearComposition()
                    code.forEach { RimeEngine.input(RimeEngine.keyCodeOf(it)) }
                    val comp = RimeEngine.composition()
                    com.aiime.keyboard.Diag.d(
                        "probe [$code] cands=${comp?.candidates?.size ?: -1} " +
                            "${comp?.candidates?.take(6)?.map { it.text + "@" + it.pageIndex }}"
                    )
                    RimeEngine.clearComposition()
                }
            }
        }
    }
}
