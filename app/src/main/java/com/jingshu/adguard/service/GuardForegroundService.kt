package com.jingshu.adguard.service

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.*
import android.util.Log
import androidx.core.app.*
import com.jingshu.adguard.R
import com.jingshu.adguard.data.db.JingShuDatabase
import com.jingshu.adguard.ui.MainActivity
import com.jingshu.adguard.util.*
import kotlinx.coroutines.*

/** Persistent foreground service displaying today's reactive ad-action count. */
class GuardForegroundService : Service() {
    companion object {
        private const val TAG = "GuardForegroundService"
        private const val CHANNEL_ID = "guard_foreground"
        private const val NOTIFICATION_ID = 1001
        private const val EXTRA_STARTED_AS_FOREGROUND = "extra_started_as_foreground"
        private const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000
        @Volatile var isRunning = false
            private set

        fun start(context: Context): Boolean = AdGuardAccessibilityService.isProtecting && runCatching {
            context.startForegroundService(Intent(context, GuardForegroundService::class.java).putExtra(EXTRA_STARTED_AS_FOREGROUND, true))
            true
        }.getOrElse {
            Log.w(TAG, "start refused by the system; guard continues without a foreground service", it)
            false
        }
        // stopService matches an Intent's component, not a SAM callback's object identity.
        @SuppressLint("ImplicitSamInstance")
        fun stop(context: Context) { context.stopService(Intent(context, GuardForegroundService::class.java)) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val notificationManager by lazy { getSystemService(NotificationManager::class.java) }
    private val contentPendingIntent by lazy {
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
    private val notificationTitle by lazy { getString(R.string.fg_service_title) }
    private var channelCreated = false
    private var foregroundStarted = false
    private var lastPrunedAt = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Fulfill startForeground contract before stopSelf when protection turns off mid-launch.
        if (!AdGuardAccessibilityService.isProtecting) {
            if (intent?.getBooleanExtra(EXTRA_STARTED_AS_FOREGROUND, false) == true && !foregroundStarted) {
                enterForeground(0)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!foregroundStarted) {
            enterForeground(0)
            foregroundStarted = true
            isRunning = true
            scope.launch { observeStatsLoop() }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        isRunning = false
        scope.cancel()
        super.onDestroy()
    }

    private fun enterForeground(adBlocked: Int) {
        if (!channelCreated) {
            val channel = NotificationChannel(CHANNEL_ID, getString(R.string.fg_service_channel_name), NotificationManager.IMPORTANCE_LOW)
                .also { it.description = getString(R.string.fg_service_channel_desc) }
                .also { it.setShowBadge(false) }
            notificationManager?.createNotificationChannel(channel)
            channelCreated = true
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(adBlocked), type)
    }

    private suspend fun observeStatsLoop() {
        val dao = JingShuDatabase.getInstance(this).statDao()
        var lastRendered: Int? = null
        while (currentCoroutineContext().isActive) {
            val now = System.currentTimeMillis()
            if (now - lastPrunedAt > 24L * 60 * 60 * 1000) {
                lastPrunedAt = now
                runCatchingCancellable { dao.deleteOlderThan(now - RETENTION_MS) }
                    .onSuccess { if (it > 0) Log.i(TAG, "pruned $it expired stat row(s)") }
                    .onFailure { Log.w(TAG, "prune stats failed", it) }
            }
            val today = DayWindow.of()
            runCatchingCancellable {
                withTimeoutOrNull((today.end - System.currentTimeMillis()).coerceAtLeast(1_000L)) {
                    dao.getTodayBlockedCount(today.start, today.end).collect { adBlocked ->
                        if (adBlocked != lastRendered) {
                            lastRendered = adBlocked
                            val notification = buildNotification(adBlocked)
                            withContext(Dispatchers.Main) { notificationManager?.notify(NOTIFICATION_ID, notification) }
                        }
                    }
                }
            }.onFailure {
                Log.w(TAG, "observe stats failed", it)
                delay(5_000L)
            }
        }
    }

    private fun buildNotification(adBlocked: Int): Notification = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_shield)
        .setContentTitle(notificationTitle)
        .setContentText(getString(R.string.fg_service_text, adBlocked))
        .setContentIntent(contentPendingIntent)
        .setOngoing(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .build()
}
