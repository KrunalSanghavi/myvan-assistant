package io.github.krunalsanghavi.myvan.service.logger

import android.content.Context
import android.content.Intent
import io.github.krunalsanghavi.myvan.core.domain.CheckpointStore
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

    /** Opens a transport. [scope] lives as long as the session; [attempt] counts reconnects. */
    suspend fun connect(scope: CoroutineScope, attempt: Int, demo: Boolean): ByteTransport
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
            _state.value = SessionState(status = SessionStatus.Connecting)
            app.startForegroundService(Intent(app, LoggerService::class.java).setAction(LoggerService.ACTION_START))
        }
    }

    override fun stop() {
        demoJob?.cancel()
        demoJob = null
        if (running && !_state.value.demo) app.startService(Intent(app, LoggerService::class.java).setAction(LoggerService.ACTION_STOP))
    }

    /** Runs one session to its end; the service calls this for real sessions. */
    internal suspend fun run(demo: Boolean): EndReason = coroutineScope {
        val session = LoggerSession(
            connect = { attempt -> deps.connect(this, attempt, demo) },
            drives = deps.drives,
            checkpoints = deps.checkpoints,
            clock = System::currentTimeMillis,
            persist = !demo,
            fuelPricePerL = deps.fuelPricePerL,
            resetPauseMs = if (demo) 50 else 400,
        )
        val mirror = launch { session.state.collect { if (it.status !is SessionStatus.Idle) _state.value = it } }
        var reason = EndReason.STOPPED
        try {
            reason = session.run()
            reason
        } finally {
            mirror.cancel()
            _state.value = SessionState(status = SessionStatus.Idle(reason.message.takeIf { reason != EndReason.STOPPED }), demo = demo)
        }
    }
}
