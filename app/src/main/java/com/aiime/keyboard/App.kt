package com.aiime.keyboard

import android.app.Application
import com.aiime.keyboard.data.CandidateMemory
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.PredictMemory
import com.aiime.keyboard.data.UsageStats
import com.aiime.keyboard.rime.RimeEngine
import com.aiime.keyboard.theme.SkinManager
import com.aiime.keyboard.ui.CjkFont

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        // 记住当前在前台的 Activity：后台下载完成时才知道能不能直接弹安装器
        registerActivityLifecycleCallbacks(Foreground)
        // 皮肤/明暗在任何界面起来之前定好，否则设置页会先闪一下系统配色
        SkinManager.init(this)
        UsageStats.init(this)
        PredictMemory.init(this)
        CandidateMemory.init(this)
        // 升级后词库可能要重新部署（百万词条，慢机要几十秒）。
        // 进程一起来就在后台预热，别等到用户弹键盘敲字时才开始，
        // 否则第一屏键盘看着能点、候选区却一直是空的。
        RimeEngine.prepareAsync(this)
        // 候选字体是 12MB 的扩展区 OTF，第一次建候选格时才去解析要 100ms 以上，
        // 正好卡在「敲第一个键」那一帧。这里提前在后台备好，敲字时只是读缓存。
        Thread({ runCatching { CjkFont.get(this) } }, "cjk-font-preload").start()
    }
}
