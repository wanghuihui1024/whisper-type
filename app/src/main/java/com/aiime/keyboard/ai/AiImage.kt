package com.aiime.keyboard.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * 把相册图片变成可直接塞进 /chat/completions 的 data URL。
 *
 * 不做 multipart：OpenAI 兼容协议的多模态输入就是 content 数组里的
 * image_url，data URL 不需要额外图床，也不会把用户图片传到第三方存储。
 *
 * 限制：最长边 1280、JPEG 质量降到 80 以下、总字节不超过 ~700KB。
 * 输入法场景首字延迟是硬指标，原图动辄 4~8MB，base64 后 JSON 会撑到 10MB，
 * 服务端解码也要多花好几秒。
 */
object AiImage {

    /** 图片从相册回来时 IME 输入框可能还没就绪，先寄存在这里（同一进程） */
    @Volatile
    var pending: String? = null

    private const val MAX_EDGE = 1280
    private const val MAX_BYTES = 700_000

    fun takePending(): String? = pending.also { pending = null }

    fun encode(context: Context, uri: Uri): String {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw AiException("无法读取这张图片")
        val bitmap = decode(context, uri, bytes)
        val jpeg = compress(bitmap)
        bitmap.recycle()
        return "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP)
    }

    private fun decode(context: Context, uri: Uri, bytes: ByteArray): Bitmap {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ImageDecoder 默认按 EXIF 转正，相册里拍的照片不会躺倒
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val scale = maxOf(info.size.width, info.size.height).toFloat() / MAX_EDGE
                if (scale > 1f) {
                    decoder.setTargetSize(
                        (info.size.width / scale).toInt().coerceAtLeast(1),
                        (info.size.height / scale).toInt().coerceAtLeast(1)
                    )
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val scale = maxOf(bounds.outWidth, bounds.outHeight).toFloat() / MAX_EDGE
            val sample = if (scale > 1f) scale.toInt().coerceAtLeast(1) else 1
            val decoded = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample }
            ) ?: throw AiException("图片格式不支持")
            rotateOld(context, uri, decoded)
        }
        return flatten(raw)
    }

    /** Android 8.x 没有 ImageDecoder，用 MediaStore 的 ORIENTATION 手工转正 */
    private fun rotateOld(context: Context, uri: Uri, src: Bitmap): Bitmap {
        val angle = runCatching {
            context.contentResolver.query(
                uri, arrayOf(MediaStore.Images.ImageColumns.ORIENTATION), null, null, null
            )?.use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            } ?: 0
        }.getOrDefault(0)
        if (angle == 0 || angle == 360) return src
        val m = Matrix().apply { postRotate(angle.toFloat()) }
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        if (out !== src) src.recycle()
        return out
    }

    /** JPEG 没有透明通道，截图里的透明像素不铺白底会变成一块黑 */
    private fun flatten(src: Bitmap): Bitmap {
        if (!src.hasAlpha()) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.RGB_565)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, 0f, 0f, null)
        src.recycle()
        return out
    }

    private fun compress(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        var quality = 82
        while (true) {
            out.reset()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= MAX_BYTES || quality <= 45) break
            quality -= 10
        }
        return out.toByteArray()
    }
}
