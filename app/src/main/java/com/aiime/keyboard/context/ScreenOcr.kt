package com.aiime.keyboard.context

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import com.aiime.keyboard.Diag
import com.aiime.keyboard.ime.AiImeService
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions

/**
 * 截图 + 本地 OCR 兜底。
 *
 * 微信 8.0.52 起不再把界面文字交给第三方无障碍服务：root 有包名，
 * 子节点为空、className 为空，读屏这条路一个字都拿不到（QQ、设置页都正常）。
 * 只剩「先截屏、再在本地认字」这一条不依赖对方配合的路。
 *
 * 截图走 [AccessibilityService.takeScreenshot]（API 30+），是系统给无障碍服务的正规能力，
 * 不需要 MediaProjection 那种录屏授权弹窗；识别用 ML Kit 中文模型（bundled 版，离线），
 * 整条链路不发任何网络请求。
 */
object ScreenOcr {

    /** 两次截图的最小间隔：无障碍事件很密，不节流会把 CPU 和电耗顶上去（聊天页滚动时尤其明显） */
    private const val MIN_INTERVAL_MS = 1800L

    private val main = Handler(Looper.getMainLooper())

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    @Volatile
    private var inFlight = false

    @Volatile
    private var lastAt = 0L

    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /**
     * 截一张图并识别成文字行。
     *
     * @param onLines 识别完成回调（主线程）。空列表表示没认出可用内容，调用方别覆盖已有上下文。
     * @return true 表示这次真的发起了截图（节流/并发时返回 false）
     */
    fun capture(
        service: AccessibilityService,
        pkg: String,
        onLines: (List<String>) -> Unit
    ): Boolean {
        if (!supported) return false
        // 双保险：安全输入模式（密码框/银行支付）下即使调用方漏判也不截图
        if (AiImeService.secureInput) return false
        if (inFlight) return false
        val now = System.currentTimeMillis()
        if (now - lastAt < MIN_INTERVAL_MS) return false
        inFlight = true
        lastAt = now

        val callback = object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                ScreenContextStore.screenshotBlocked = false
                val wrapped = runCatching {
                    result.hardwareBuffer?.let { buf ->
                        Bitmap.wrapHardwareBuffer(buf, result.colorSpace)
                    }
                }.getOrNull()
                // HardwareBuffer 拿到后必须立刻还回去，否则截图管道会被拖住
                runCatching { result.hardwareBuffer?.close() }
                val bitmap = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                // wrap 出来的只读共享位图，复制成可变图后立即释放，避免屏幕像素长期驻留内存
                wrapped?.recycle()
                if (bitmap == null) {
                    Diag.d("ocr screenshot empty pkg=$pkg")
                    inFlight = false
                    return
                }
                recognize(cropChatArea(service, bitmap), pkg, onLines)
            }

            override fun onFailure(errorCode: Int) {
                Diag.d("ocr screenshot failed pkg=$pkg code=$errorCode")
                // 4 = ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS：系统没给截图能力，
                // 多半是应用更新后无障碍服务没重新绑定，需要用户关一次再开
                if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS) {
                    ScreenContextStore.screenshotBlocked = true
                    ScreenContextStore.statusListener?.invoke()
                }
                inFlight = false
            }
        }

        val launched = runCatching {
            service.takeScreenshot(Display.DEFAULT_DISPLAY, { r -> main.post(r) }, callback)
        }.onFailure {
            Diag.e("ocr takeScreenshot threw pkg=$pkg", it)
            if (it is SecurityException) {
                ScreenContextStore.screenshotBlocked = true
                ScreenContextStore.statusListener?.invoke()
            }
        }.isSuccess

        if (!launched) inFlight = false
        if (launched) {
            // 回调万一不来（ROM 丢弃截图请求）不能把 OCR 永久卡死，超时就解锁
            main.postDelayed({ inFlight = false }, 8000)
        }
        return launched
    }

    /**
     * 只保留「状态栏以下、键盘顶以上」这一块：状态栏的网速/电量、键盘和候选栏、
     * 输入法面板里的字都不是聊天内容，交给 OCR 只会添噪声。
     */
    private fun cropChatArea(service: AccessibilityService, src: Bitmap): Bitmap {
        val top = runCatching {
            val id = service.resources.getIdentifier("status_bar_height", "dimen", "android")
            if (id > 0) service.resources.getDimensionPixelSize(id) else 0
        }.getOrDefault(0)
        val bottom = ScreenContextStore.keyboardTopY
            .takeIf { it in (top + 1) until src.height }
            ?: src.height
        if (top <= 0 && bottom >= src.height) return src
        return runCatching {
            Bitmap.createBitmap(src, 0, top, src.width, bottom - top)
        }.getOrDefault(src)
    }

    private fun recognize(
        bitmap: Bitmap,
        pkg: String,
        onLines: (List<String>) -> Unit
    ) {
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { result ->
                val raw = result.textBlocks
                    .flatMap { it.lines }
                    .map { it.text.trim() }
                    .filter { it.isNotEmpty() }
                val lines = ScreenTextExtractor.cleanOcrLines(raw, ScreenContextStore.draftHint)
                Diag.d("ocr pkg=$pkg raw=${raw.size} kept=${lines.size} tail=${lines.takeLast(3)}")
                onLines(lines)
                inFlight = false
                // 屏幕像素只用这一次，识别完立即释放
                bitmap.recycle()
            }
            .addOnFailureListener { e ->
                Diag.e("ocr recognize failed pkg=$pkg", e)
                inFlight = false
                bitmap.recycle()
            }
    }
}
