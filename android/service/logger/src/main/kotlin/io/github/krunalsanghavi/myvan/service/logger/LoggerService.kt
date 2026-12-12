package io.github.krunalsanghavi.myvan.service.logger

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import io.github.krunalsanghavi.myvan.core.domain.Format
import io.github.krunalsanghavi.myvan.core.domain.SessionState
import io.github.krunalsanghavi.myvan.core.domain.SpokenAlerts
import io.github.krunalsanghavi.myvan.core.domain.SessionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the adapter connection and records the drive with the screen off (section 2): a foreground service
 * of type `connectedDevice` with a permanent notification and a Stop action. A partial wake lock is held
 * only while a drive is being recorded.
 */
class LoggerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Recording drives", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while MyVan is connected to the adapter."
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            scope.launch {
                job?.cancelAndJoin()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, notification(LoggerController.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (job?.isActive != true) {
            job = scope.launch {
                val watcher = launch {
                    while (isActive) {   // once a minute is enough for "Recording this drive · 14 min"
                        show(LoggerController.state.value)
                        delay(15_000)
                    }
                }
                val alerts = AlertOutput(this@LoggerService)
                val stateWatcher = launch {
                    LoggerController.state.collect {
                        show(it)
                        alerts.update(it.alerts, SpokenAlerts.Mode.of(LoggerController.config?.speak), System.currentTimeMillis())
                    }
                }
                try {
                    LoggerController.run(demo = false, auto = intent?.getBooleanExtra(EXTRA_AUTO, false) == true)
                } finally {
                    watcher.cancel()
                    stateWatcher.cancel()
                    alerts.close()
                    releaseWake()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWake()
        super.onDestroy()
    }

    private var shown: String? = null

    private fun show(s: SessionState) {
        val text = statusText(s)
        if (s.status is SessionStatus.Recording) holdWake() else releaseWake()
        if (text == shown) return
        shown = text
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(s))
        }
    }

    private fun notification(s: SessionState): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LoggerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_recording)
            .setContentTitle("MyVan")
            .setContentText(statusText(s))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    // Engine running: a drive is being recorded, so the phone mustn't sleep. Re-taken every update, with a timeout.
    private fun holdWake() {
        val w = wakeLock ?: getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "myvan:recording").also {
            it.setReferenceCounted(false)
            wakeLock = it
        }
        w.acquire(10 * 60 * 1000L)
    }

    private fun releaseWake() {
        wakeLock?.let { if (it.isHeld) it.release() }
    }

    companion object {
        const val ACTION_START = "io.github.krunalsanghavi.myvan.START"
        const val ACTION_STOP = "io.github.krunalsanghavi.myvan.STOP"
        const val EXTRA_AUTO = "auto"
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 1

        /** The notification's words, also used on Home. */
        fun statusText(s: SessionState, now: Long = System.currentTimeMillis()): String = when (val st = s.status) {
            is SessionStatus.Idle -> st.message ?: "Not recording."
            SessionStatus.Connecting -> "Connecting to the adapter…"
            SessionStatus.WaitingForEngine -> "Connected. Recording starts when the engine runs."
            is SessionStatus.Recording -> "Recording this drive · ${Format.duration((now - st.since) / 1000.0)}" +
                if (st.gapSec >= 1) " · ${Format.duration(st.gapSec)} missed" else ""
            is SessionStatus.Reconnecting -> "Lost the adapter. Reconnecting…"
        }
    }
}
