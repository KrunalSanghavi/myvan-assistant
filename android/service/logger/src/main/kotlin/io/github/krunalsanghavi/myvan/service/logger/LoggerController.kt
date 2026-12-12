package io.github.krunalsanghavi.myvan.service.logger

import android.Manifest
import android.content.Context
import io.github.krunalsanghavi.myvan.core.domain.Assistant
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import io.github.krunalsanghavi.myvan.core.domain.CheckpointStore
import io.github.krunalsanghavi.myvan.core.domain.DeviceConfig
import io.github.krunalsanghavi.myvan.core.domain.DriveRepository
import io.github.krunalsanghavi.myvan.core.domain.SessionState
import io.github.krunalsanghavi.myvan.core.domain.SessionStatus
import io.github.krunalsanghavi.myvan.core.domain.VanSession
import io.github.krunalsanghavi.myvan.core.obd.ByteTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the logger needs from the app: storage, and a way to reach the adapter (BLE) or the demo van. */
interface LoggerDeps {
    val drives: DriveRepository
    val checkpoints: CheckpointStore
    val fuelPricePerL: () -> Double? get() = { null }

    /** This phone's settings: the adapter, and the auto-start choices. */
    val config: StateFlow<DeviceConfig>

    /** Opens a transport. [scope] lives as long as the session; [attempt] counts reconnects. */
    suspend fun connect(scope: CoroutineScope, attempt: Int, demo: Boolean): ByteTransport

    /** The Garage's Ask, for the hands-free assistant: null when it can't be reached. */
    suspend fun askGarage(question: String): Assistant.GarageAnswer? = null
}

/**
 * The [VanSession] the screens use. A real session runs in [LoggerService], a foreground service, so it
 * keeps recording with the screen off. The demo van runs in the app only: it needs no Bluetooth or service.
 */
object LoggerController : VanSession {
    private lateinit var app: Context
    private lateinit var deps: LoggerDeps
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(SessionState())
    private var demoJob: Job? = null

    override val state: StateFlow<SessionState> = _state.asStateFlow()

    val running: Boolean get() = _state.value.status !is SessionStatus.Idle

    /** This phone's settings, once the app has started. */
    internal val config: DeviceConfig? get() = if (::deps.isInitialized) deps.config.value else null

    internal suspend fun askGarage(question: String): Assistant.GarageAnswer? = if (::deps.isInitialized) deps.askGarage(question) else null

    fun init(context: Context, deps: LoggerDeps) {
        app = context.applicationContext
        this.deps = deps
    }

    /** For a real session the caller has asked for Nearby devices and notifications first. */
    override fun start(demo: Boolean) {
        if (running) return
        if (demo) {
            demoJob = scope.launch { run(demo = true) }
        } else {
            startService(auto = false)
        }
    }

    /**
     * A trigger fired (section 3): the adapter appeared, the phone joined the van's Bluetooth, or it started
     * charging. Starts a session only if auto-start is on, an adapter is picked, Nearby devices is allowed,
     * and nothing is running. The companion association lets it start the service from the background.
     */
    fun autoStart(context: Context, why: String) {
        val c = config ?: return   // the Application sets the controller up before any trigger runs
        if (running || !c.autoStart || c.adapter == null) return
        if (app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        Log.i("MyVan", "Auto-start: $why")
        runCatching { startService(auto = true) }.onFailure { Log.w("MyVan", "Couldn't start recording by itself", it) }
    }

    private fun startService(auto: Boolean) {
        _state.value = SessionState(status = SessionStatus.Connecting)
        app.startForegroundService(
            Intent(app, LoggerService::class.java).setAction(LoggerService.ACTION_START).putExtra(LoggerService.EXTRA_AUTO, auto),
        )
    }

    override fun stop() {
        demoJob?.cancel()
        demoJob = null
        if (running && !_state.value.demo) app.startService(Intent(app, LoggerService::class.java).setAction(LoggerService.ACTION_STOP))
    }

    /** Runs one session to its end; the service calls this for real sessions. */
    internal suspend fun run(demo: Boolean, auto: Boolean = false): EndReason = coroutineScope {
        val session = LoggerSession(
            connect = { attempt -> deps.connect(this, attempt, demo) },
            drives = deps.drives,
            checkpoints = deps.checkpoints,
            clock = System::currentTimeMillis,
            persist = !demo,
            fuelPricePerL = deps.fuelPricePerL,
            resetPauseMs = if (demo) 50 else 400,
            autoStarted = auto,
            sleepAdapter = { !demo && deps.config.value.sleepAdapter },
            garage = true,
        )
        val mirror = launch { session.state.collect { if (it.status !is SessionStatus.Idle) _state.value = it } }
        var reason = EndReason.STOPPED
        try {
            reason = session.run()
            reason
        } finally {
            if (!demo && deps.config.value.startOnCharge) ChargingJob.schedule(app, afterSession = true)
            mirror.cancel()
            _state.value = SessionState(status = SessionStatus.Idle(reason.message.takeIf { reason != EndReason.STOPPED }), demo = demo)
        }
    }
}
