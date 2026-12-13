package com.aiime.keyboard.data

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 接收系统下载器的「下载完成」广播。
 *
 * 为什么不能只靠轮询：App 一进后台就可能被系统冻结进程，主线程的 Handler
 * 不再被调度，轮询协程自然也停了，用户下载完根本不知道。
 * 系统广播能把被冻结的进程唤醒，这是后台下载唯一可靠的完成信号。
 *
 * 权限 RECEIVE_DOWNLOAD_COMPLETED 是 normal 级，装包即授予。
 */
class UpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (id < 0) return

        // 校验签名要读文件，别卡住主线程
        val pending = goAsync()
        Thread({
            try {
                Updater.onSystemDownloadComplete(context.applicationContext, id)
            } finally {
                pending.finish()
            }
        }, "update-download-done").start()
    }
}
