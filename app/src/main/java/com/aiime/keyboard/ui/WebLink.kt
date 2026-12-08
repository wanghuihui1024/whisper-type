package com.aiime.keyboard.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.aiime.keyboard.R

/**
 * 打开厂商官网。
 *
 * 只交给系统浏览器（ACTION_VIEW），不在应用内嵌 WebView：注册、支付、验证码
 * 这些流程交给浏览器最稳，也不会因为 WebView 版本差异出问题。
 * 没装浏览器 / 被管控设备拦截时给一条提示，不要让点击变成闪退。
 */
object WebLink {

    fun open(context: Context, url: String): Boolean {
        if (url.isBlank()) return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            toast(context)
            false
        } catch (e: Exception) {
            toast(context)
            false
        }
    }

    private fun toast(context: Context) {
        Toast.makeText(context, R.string.toast_no_browser, Toast.LENGTH_SHORT).show()
    }
}
