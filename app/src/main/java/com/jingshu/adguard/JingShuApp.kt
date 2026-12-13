package com.jingshu.adguard

import android.app.Application
import android.app.NotificationManager
import android.util.Log
import com.jingshu.adguard.engine.RuleEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class JingShuApp : Application() {
    override fun onCreate() {
        super.onCreate()
        RuleEngine.getInstance().loadBundledRules()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                getSystemService(NotificationManager::class.java)?.deleteNotificationChannel("download_block")
            }.onFailure { Log.w("JingShuApp", "remove obsolete notification channel failed", it) }
        }
    }
}
