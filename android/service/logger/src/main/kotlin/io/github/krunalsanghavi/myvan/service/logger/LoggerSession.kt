package io.github.krunalsanghavi.myvan.service.logger

import io.github.krunalsanghavi.myvan.core.domain.Rules
import io.github.krunalsanghavi.myvan.core.domain.CheckpointStore
import io.github.krunalsanghavi.myvan.core.domain.DriveRepository
import io.github.krunalsanghavi.myvan.core.domain.DriveTracker
import io.github.krunalsanghavi.myvan.core.domain.SessionState
import io.github.krunalsanghavi.myvan.core.domain.SessionStatus
import io.github.krunalsanghavi.myvan.core.model.DriveSummary
import io.github.krunalsanghavi.myvan.core.obd.AdapterLink
import io.github.krunalsanghavi.myvan.core.obd.ByteTransport
import io.github.krunalsanghavi.myvan.core.obd.NotAnElm327
import io.github.krunalsanghavi.myvan.core.obd.Poller
import io.github.krunalsanghavi.myvan.core.obd.SafeCommand
import io.github.krunalsanghavi.myvan.core.obd.connectVan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** Why a session ended, in plain English for Home and the notification. */
enum class EndReason(val message: String) {
    ENGINE_OFF("The engine was off for 5 minutes, so recording stopped."),
    LOST("Couldn't reach the adapter for 5 minutes, so recording stopped. The drive so far is saved."),
    NOT_AN_ADAPTER("That Bluetooth device isn't an OBD adapter. Pick the adapter again."),
    VAN_OFF("Started by itself, but the van didn't answer, so it stopped. It starts again next time the van does."),
    STOPPED("Recording stopped."),
}

/**
 * One logging session (sections 2 and B): connect, poll, record the drive, reconnect after drops.
 * No Android here, so it runs on the JVM in tests against the demo van.
 *
 * - Reconnects at [retryDelaysMs] (1, 2, 5, 10 s, then every 10 s). [connect] gets the attempt number,
 *   so the BLE transport can switch to waiting for the adapter (`autoConnect`) after the quick tries.
 * - The drive stays open across drops; the missed time is counted as a gap. After [lostLimitMs]
 *   without the adapter, the drive is saved as it was last seen and the session ends.
 * - The drive in progress is checkpointed every [checkpointMs].
 * - The session ends after the engine has been off for [engineOffLimitMs], first putting the adapter to
 *   sleep (`ATLP`) if [sleepAdapter] says so.
 * - Started by a trigger ([autoStarted]) rather than the owner: if the van never answers within
 *   [vanOffLimitMs], the van isn't really on, so the session ends quickly (section 3, "van-on check").
 *
 * @param persist false for the demo van: its drives are kept in memory only, as in the web app.
 */
class LoggerSession(
    private val connect: suspend (attempt: Int) -> ByteTransport,
    private val drives: DriveRepository,
    private val checkpoints: CheckpointStore,
    private val clock: () -> Long,
    private val persist: Boolean = true,
    /** Lets the Garage page reach the adapter through this session (off in tests). */
    private val garage: Boolean = false,
    private val fuelPricePerL: () -> Double? = { null },
    private val retryDelaysMs: List<Long> = listOf(1_000, 2_000, 5_000, 10_000),
    private val lostLimitMs: Long = 300_000,
    private val engineOffLimitMs: Long = 300_000,
    private val checkpointMs: Long = 30_000,
    private val resetPauseMs: Long = 400,
    private val autoStarted: Boolean = false,
    private val vanOffLimitMs: Long = 60_000,
    private val sleepAdapter: () -> Boolean = { false },
) {
    private val _state = MutableStateFlow(SessionState(status = SessionStatus.Connecting, demo = !persist))
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val toSave = ArrayList<DriveSummary>()
    private val tracker = DriveTracker({ toSave += it }, fuelPricePerL)

    /** Demo drives, kept only while the session runs. */
    val demoDrives = mutableListOf<DriveSummary>()

    private class EngineOff : Exception()

    /** Set when the van answered on the current connection; a later drop starts a fresh 5 minutes. */
    private var reachedVan = false
    private var everReachedVan = false
    /** The last reason the link failed, shown while reconnecting. */
    private var problem: String? = null

    suspend fun run(): EndReason {
        if (persist) tracker.pending = checkpoints.load()
        var attempt = 0
        var lostSince: Long? = null
        try {
            while (true) {
                if (attempt > 0) setStatus(SessionStatus.Reconnecting(lostSince ?: clock(), problem))
                val transport = try {
                    connect(attempt)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    problem = e.message ?: "Couldn't reach the adapter."
                    null
                }
                if (transport != null) {
                    record(transport)?.let { return it }
                    if (reachedVan) {
                        reachedVan = false
                        attempt = 0
                        lostSince = null
                    }
                }
                val now = clock()
                val since = lostSince ?: now.also { lostSince = it }
                if (autoStarted && !everReachedVan && now - since > vanOffLimitMs) return EndReason.VAN_OFF
                if (now - since > lostLimitMs) {
                    tracker.drive?.let { tracker.endDrive(it, it.lastSeen) }
                    flush()
                    return EndReason.LOST
                }
                setStatus(SessionStatus.Reconnecting(since, problem))
                delay(retryDelaysMs[minOf(attempt, retryDelaysMs.lastIndex)])
                attempt++
            }
        } finally {
            withContext(NonCancellable) {
                // Stopped by the owner or the system: what's recorded so far stays as the checkpoint, so the
                // next session picks the drive up again, or saves it if it's too old.
                flush()
                if (persist) tracker.drive?.let { checkpoints.save(it) } ?: run { if (persist) checkpoints.clear() }
                setStatus(SessionStatus.Idle())
            }
        }
    }

    // Fuel sloshes in the tank, so the level shown and used for alerts is the middle of the last 15 readings (as in the web app).
    private val fuelRaw = ArrayDeque<Double>()

    private fun shown(key: String, v: Double): Double {
        if (key != "fuel") return v
        fuelRaw.addLast(v)
        if (fuelRaw.size > 15) fuelRaw.removeFirst()
        val s = fuelRaw.sorted()
        val m = s.size shr 1
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
    }

    /** A new value for the screens and alerts. */
    private fun show(key: String, value: Double) = _state.update { s ->
        val values = s.values + (key to shown(key, value))
        s.copy(values = values, alerts = Rules.evaluate(values, fuelRaw.size))
    }

    /** Talks to the van until the link ends. Null means "lost: reconnect"; anything else ends the session. */
    private suspend fun record(transport: ByteTransport): EndReason? = coroutineScope {
        val link = AdapterLink(transport, this)
        try {
            val info = link.connectVan(resetPauseMs)
            if (garage) GarageBridge.attach(link, info) { k, v -> show(k, v) }
            reachedVan = true
            everReachedVan = true
            var lastCp = clock()
            var engineOffSince: Long? = null
            setStatus(SessionStatus.WaitingForEngine)
            Poller(link, info.supported, clock).readings().collect { r ->
                tracker.onReading(r)
                val now = clock()
                tracker.tick(now)
                flush()
                show(r.key, r.value)
                val d = tracker.drive
                setStatus(if (d != null) SessionStatus.Recording(d.start, d.gapSec) else SessionStatus.WaitingForEngine)
                if (persist && now - lastCp >= checkpointMs) {
                    lastCp = now
                    if (d != null) checkpoints.save(d) else checkpoints.clear()
                }
                if (tracker.engineRunning) engineOffSince = null
                else if (now - (engineOffSince ?: now.also { engineOffSince = it }) > engineOffLimitMs) throw EngineOff()
            }
            problem = if (transport.incoming.isClosedForReceive) "The adapter disconnected." else "The van stopped answering."
            null   // the link stopped (timeouts, bus errors or a dropped connection)
        } catch (e: EngineOff) {
            if (sleepAdapter()) runCatching { link.control(SafeCommand.at(SafeCommand.At.LOW_POWER)) }
            EndReason.ENGINE_OFF
        } catch (e: NotAnElm327) {
            EndReason.NOT_AN_ADAPTER
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = when {
                transport.incoming.isClosedForReceive -> "The adapter disconnected."
                !reachedVan && e.message != null -> "The adapter answered, but the van didn't (${e.message}). Is the ignition on?"
                e.message != null -> e.message
                else -> "The van didn't answer. Is the ignition on?"
            }
            null   // the van didn't answer (ignition off) or the link failed: try again
        } finally {
            withContext(NonCancellable) {
                if (garage) GarageBridge.detach()
                link.close()
                runCatching { transport.close() }
            }
        }
    }

    private suspend fun flush() {
        if (toSave.isEmpty()) return
        val done = toSave.toList()
        toSave.clear()
        for (d in done) if (persist) drives.add(d) else demoDrives += d
        if (persist && tracker.drive == null) checkpoints.clear()
    }

    private fun setStatus(s: SessionStatus) {
        if (_state.value.status != s) _state.update { it.copy(status = s) }
    }
}
