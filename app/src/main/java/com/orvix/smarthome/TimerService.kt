package com.orvix.smarthome

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class TimerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    companion object {
        const val CHANNEL = "orvix_timer"
        const val NOTIF_ID = 4101
        const val ACTION_CANCEL = "com.orvix.smarthome.TIMER_CANCEL"

        fun sync(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, TimerService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL, "Relay timers", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            TimerManager.timers.value.keys.toList().forEach { TimerManager.cancel(it) }
        }
        val first = build(TimerManager.timers.value.values.toList())
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, first)
        }
        if (watcher == null) {
            watcher = scope.launch {
                TimerManager.timers.collect { map ->
                    if (map.isEmpty()) {
                        releaseLock()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        holdLock(map.values.maxOf { it.endAt })
                        getSystemService(NotificationManager::class.java)
                            .notify(NOTIF_ID, build(map.values.toList()))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun holdLock(lastEnd: Long) {
        try {
            val ms = (lastEnd - System.currentTimeMillis()).coerceAtLeast(0) + 60000L
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "orvix:timer").apply {
                    setReferenceCounted(false)
                }
            }
            wakeLock?.acquire(ms)
        } catch (_: Exception) {
        }
    }

    private fun releaseLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
    }

    private fun build(list: List<RelayTimer>): Notification {
        val soonest = list.minByOrNull { it.endAt }
        val title: String
        val text: String
        if (soonest == null) {
            title = "ORVIX timer"
            text = ""
        } else if (list.size == 1) {
            title = soonest.label.ifBlank { "Relay" }
            text = if (soonest.turnOn) "Will turn ON when the timer ends" else "Will turn OFF when the timer ends"
        } else {
            title = list.size.toString() + " timers running"
            text = "Next: " + soonest.label.ifBlank { "Relay" } + (if (soonest.turnOn) " ON" else " OFF")
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val cancel = PendingIntent.getService(
            this, 1,
            Intent(this, TimerService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "Cancel", cancel)
        if (soonest != null) {
            b.setWhen(soonest.endAt)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
        }
        return b.build()
    }

    override fun onDestroy() {
        releaseLock()
        scope.cancel()
        super.onDestroy()
    }
}
