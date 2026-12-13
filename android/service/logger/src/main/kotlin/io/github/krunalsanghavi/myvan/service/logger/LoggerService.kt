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
import kotlinx.coroutines.withContext

/**
 * Keeps the adapter connection and records the drive with the screen off (section 2): a foreground service
 * of type `connectedDevice` with a permanent notification and a Stop action. A partial wake lock is held
 * only while a drive is being recorded. With the hands-free assistant on, the service also has the `microphone`
 * type and [Leo] listens for its name, but only while this service runs (the van is on): never otherwise.
 * Android lets the microphone start only while the app is on screen, so when a drive starts by itself with the
 * phone in a pocket, the notification offers "Wake Leo", which opens the app for a moment to switch it on.
 */
class LoggerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var leo: Leo? = null
    /** The assistant is on, but Android wouldn't let the service use the microphone yet. */
    private var leoBlocked = false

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
        if (intent?.action == ACTION_LEO) {
            // The app is on screen (it sends this from onStart), so the microphone may start now.
            if (job?.isActive == true) { promote(); scope.launch { syncLeo() } } else if (job == null) stopSelf()
            return START_NOT_STICKY
        }
        promote()
        if (job?.isActive != true) {
            job = scope.launch {
                val watcher = launch {
                    while (isActive) {   // once a minute is enough for "Recording this drive · 14 min"
                        show(LoggerController.state.value)
                        syncLeo()   // the owner may turn the assistant on or off mid-drive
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
                    withContext(Dispatchers.Main) { leo?.stop(); leo = null }
                    alerts.close()
                    releaseWake()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun wantsLeo() = LoggerController.config?.assistant == true &&
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Foreground with the microphone type when the assistant is on and Android allows it; otherwise without. */
    private fun promote() {
        val n = notification(LoggerController.state.value)
        if (wantsLeo()) {
            try {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                leoBlocked = false
                return
            } catch (_: SecurityException) {
                leoBlocked = true   // started from the background: Android keeps the microphone off until the app is opened
            }
        } else leoBlocked = false
        startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
    }

    private suspend fun syncLeo() = withContext(Dispatchers.Main) {
        val want = wantsLeo() && !leoBlocked && !LoggerController.state.value.demo
        val l = leo
        if (want && l == null) {
            leo = Leo(
                this@LoggerService, config = { LoggerController.config }, state = { LoggerController.state.value },
                ask = { LoggerController.askGarage(it) },
            ).also { it.start() }
        } else if (!want && l != null) {
            l.stop(); leo = null
        }
        shown = null
        show(LoggerController.state.value)
    }

    override fun onDestroy() {
        leo?.stop()
        leo = null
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
        val name = LoggerController.config?.assistantName ?: "Leo"
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LoggerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_recording)
            .setContentTitle("MyVan Assistant")
            .setContentText(statusText(s) + if (leo != null) " · $name is listening" else "")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .apply {
                // Opening the app switches the microphone on (MainActivity sends ACTION_LEO when it starts).
                if (leoBlocked && open != null) addAction(Notification.Action.Builder(null, "Wake $name", open).build())
            }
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
        /** From the app when it comes on screen: start the assistant's microphone if a drive is running. */
        const val ACTION_LEO = "io.github.krunalsanghavi.myvan.LEO"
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
            is SessionStatus.Reconnecting -> "Lost the adapter. Reconnecting…" + (st.why?.let { " ($it)" } ?: "")
        }
    }
}
