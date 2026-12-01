package com.aiime.keyboard

import android.app.Application
import com.aiime.keyboard.data.Prefs
import com.aiime.keyboard.data.PredictMemory
import com.aiime.keyboard.data.UsageStats

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        UsageStats.init(this)
        PredictMemory.init(this)
    }
}
