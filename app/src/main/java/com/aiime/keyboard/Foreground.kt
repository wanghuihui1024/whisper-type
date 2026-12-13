package com.aiime.keyboard

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.lang.ref.WeakReference

/**
 * 记住当前处于前台（resumed）的 Activity。
 *
 * 后台下载完成时要决定「直接弹安装器」还是「发通知让用户点」，
 * 只有真的在前台才能弹窗——后台 Activity 弹窗会抛 BadTokenException。
 */
object Foreground : Application.ActivityLifecycleCallbacks {

    private var ref = WeakReference<Activity>(null)

    /** 当前在前台的 Activity，没有则 null。 */
    val current: Activity? get() = ref.get()

    override fun onActivityResumed(activity: Activity) {
        ref = WeakReference(activity)
    }

    override fun onActivityPaused(activity: Activity) {
        if (ref.get() === activity) ref = WeakReference(null)
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (ref.get() === activity) ref = WeakReference(null)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
