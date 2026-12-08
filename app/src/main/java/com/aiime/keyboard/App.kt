package com.aiime.keyboard

import android.app.Application
import com.aiime.keyboard.data.CandidateMemory
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.PredictMemory
import com.aiime.keyboard.data.UsageStats
import com.aiime.keyboard.theme.SkinManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        // 皮肤/明暗在任何界面起来之前定好，否则设置页会先闪一下系统配色
        SkinManager.init(this)
        UsageStats.init(this)
        PredictMemory.init(this)
        CandidateMemory.init(this)
    }
}
