package com.aiime.keyboard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.aiime.keyboard.rime.RimeEngine

/**
 * 升级安装完成的瞬间就预热词库。
 *
 * 用户更新完往往立刻回聊天框弹键盘，这时若 librime 还在部署百万词条，
 * 键盘能显示但敲字没候选。把部署提前到安装回调里，跟用户切回应用的
 * 时间重叠，基本察觉不到等待。
 */
class UpgradeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        RimeEngine.prepareAsync(context.applicationContext)
    }
}
