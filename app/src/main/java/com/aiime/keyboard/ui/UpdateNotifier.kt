package com.aiime.keyboard.ui

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aiime.keyboard.EXTRA_INSTALL_READY
import com.aiime.keyboard.MainActivity
import com.aiime.keyboard.R

/**
 * 后台下载完成 / 失败的通知。
 *
 * 下载交给系统下载器后，用户完全可以把 App 切到后台甚至杀掉，
 * 完成后只能靠通知把人叫回来点安装——通知点开直接进 MainActivity，
 * MainActivity.onResume 里会把待装的包续上。
 */
object UpdateNotifier {

    private const val CHANNEL_ID = "update"
    private const val NOTIF_ID_READY = 1001
    private const val NOTIF_ID_FAILED = 1002

    private fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun channel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val ch = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.update_notif_channel),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.getString(R.string.update_notif_channel_desc)
        }
        nm.createNotificationChannel(ch)
    }

    /** 下载完成，点通知直接进安装。 */
    fun notifyReady(context: Context, versionName: String) {
        if (!canNotify(context)) return
        val app = context.applicationContext
        channel(app)
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        val title = app.getString(R.string.update_notif_ready_title, versionName.ifBlank { "" })
        val n = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(app.getString(R.string.update_notif_ready_text))
            .setAutoCancel(true)
            .setContentIntent(openApp(app, NOTIF_ID_READY))
            .build()
        nm.notify(NOTIF_ID_READY, n)
    }

    /** 下载失败。 */
    fun notifyFailed(context: Context) {
        if (!canNotify(context)) return
        val app = context.applicationContext
        channel(app)
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        val n = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(app.getString(R.string.update_failed))
            .setContentText(app.getString(R.string.update_failed_body))
            .setAutoCancel(true)
            .setContentIntent(openApp(app, NOTIF_ID_FAILED))
            .build()
        nm.notify(NOTIF_ID_FAILED, n)
    }

    private fun openApp(context: Context, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_INSTALL_READY, true)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
