package com.aiime.keyboard

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.aiime.keyboard.ai.AiException
import com.aiime.keyboard.ai.AiImage
import com.aiime.keyboard.ime.AiImeService

/**
 * 输入法面板里的「图片」按钮借这个透明 Activity 调系统相册。
 *
 * Service 没有 startActivityForResult，IME 自己拿不到相册的 onActivityResult；
 * 用一个一闪而过的 Activity 接住 Uri，转成 data URL 再交回键盘面板。
 */
class ImagePickActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pick = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        runCatching {
            startActivityForResult(Intent.createChooser(pick, "选择图片"), REQ_IMAGE)
        }.onFailure {
            finish()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_IMAGE && resultCode == RESULT_OK) {
            val uri: Uri? = data?.data
            if (uri != null) {
                runCatching { AiImage.encode(this, uri) }
                    .onSuccess { url ->
                        // 优先直接交给活着的输入法面板；面板还没起来就寄存，稍后自取
                        if (AiImeService.instance?.onAskImagePicked(url) != true) {
                            AiImage.pending = url
                        }
                    }
                    .onFailure { e ->
                        android.widget.Toast.makeText(
                            this,
                            (e as? AiException)?.message ?: "图片读取失败",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
            }
        }
        finish()
    }

    private companion object {
        const val REQ_IMAGE = 42
    }
}
