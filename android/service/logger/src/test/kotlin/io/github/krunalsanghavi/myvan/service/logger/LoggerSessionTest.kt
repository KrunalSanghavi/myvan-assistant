package io.github.krunalsanghavi.myvan.service.logger

import io.github.krunalsanghavi.myvan.core.domain.ActiveDrive
import io.github.krunalsanghavi.myvan.core.domain.CheckpointStore
import io.github.krunalsanghavi.myvan.core.domain.DriveRepository
import io.github.krunalsanghavi.myvan.core.domain.SessionStatus
import io.github.krunalsanghavi.myvan.core.model.DriveSummary
import io.github.krunalsanghavi.myvan.core.obd.ByteTransport
import io.github.krunalsanghavi.myvan.core.testing.Fault
import io.github.krunalsanghavi.myvan.core.testing.FaultScript
import io.github.krunalsanghavi.myvan.core.testing.FakeVanTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import java.io.IOException
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LoggerSessionTest {
    private class Drives : DriveRepository {
        val saved = mutableListOf<DriveSummary>()
        override val drives = MutableStateFlow<List<DriveSummary>>(emptyList())
        override suspend fun add(drive: DriveSummary) { saved += drive }
    }

    private class Checkpoints : CheckpointStore {
        var cp: ActiveDrive? = null
        var saves = 0
        override suspend fun load() = cp
        override suspend fun save(drive: ActiveDrive) { cp = drive.copy(); saves++ }
        override suspend fun clear() { cp = null }
    }

    private fun TestScope.session(drives: Drives, cps: Checkpoints, connect: suspend (Int) -> ByteTransport) =
        LoggerSession(connect, drives, cps, { testScheduler.currentTime })

    @Test
    fun recordsTheDemoVanAndCheckpointsTheDrive() = runTest {
        val drives = Drives()
        val cps = Checkpoints()
        val s = session(drives, cps) { FakeVanTransport(backgroundScope, { testScheduler.currentTime }) }
        val run = backgroundScope.async { s.run() }
        advanceTimeBy(95_000)
        assertIs<SessionStatus.Recording>(s.state.value.status)
        assertTrue(cps.saves >= 2, "a checkpoint every 30 s")
        assertTrue(s.state.value.values.keys.containsAll(listOf("rpm", "speed", "ect")))
        run.cancel()
        advanceTimeBy(100)
        assertNotNull(cps.cp, "stopping keeps the drive as the checkpoint, to pick up next time")
    }

    @Test
    fun aDroppedConnectionReconnectsIntoTheSameDrive() = runTest {
        val drives = Drives()
        val cps = Checkpoints()
        val vans = mutableListOf<FakeVanTransport>()
        val s = session(drives, cps) { FakeVanTransport(backgroundScope, { testScheduler.currentTime }).also { vans += it } }
        backgroundScope.async { s.run() }
        advanceTimeBy(60_000)
        val start = (s.state.value.status as SessionStatus.Recording).since
        vans.last().close()   // Bluetooth dropped
        advanceTimeBy(15_000)
        assertEquals(2, vans.size, "connected again")
        val now = assertIs<SessionStatus.Recording>(s.state.value.status)
        assertEquals(start, now.since, "the same drive carried on")
    }

    @Test
    fun fiveMinutesWithoutTheAdapterSavesTheDriveAndEnds() = runTest {
        val drives = Drives()
        val cps = Checkpoints()
        var first: FakeVanTransport? = null
        val s = session(drives, cps) { attempt ->
            if (first == null) FakeVanTransport(backgroundScope, { testScheduler.currentTime }).also { first = it }
            else throw IOException("not in range (attempt $attempt)")
        }
        val run = backgroundScope.async { s.run() }
        advanceTimeBy(180_000)
        first!!.close()
        advanceTimeBy(320_000)
        assertEquals(EndReason.LOST, run.await())
        assertEquals(1, drives.saved.size)
        assertTrue(drives.saved[0].dur in 170..181, "ended when last seen, not when given up: ${drives.saved[0].dur}")
        assertNull(cps.cp)
    }

    // The owner saw "Reconnecting" with no idea why: the status now carries the last problem.
    @Test
    fun reconnectingSaysWhy() = runTest {
        var first: FakeVanTransport? = null
        val s = session(Drives(), Checkpoints()) { attempt ->
            if (first == null) FakeVanTransport(backgroundScope, { testScheduler.currentTime }).also { first = it }
            else throw IOException("Couldn't reach the adapter over classic Bluetooth (read failed)")
        }
        backgroundScope.async { s.run() }
        advanceTimeBy(30_000)
        first!!.close()
        advanceTimeBy(1_000)
        assertEquals("The adapter disconnected.", assertIs<SessionStatus.Reconnecting>(s.state.value.status).why)
        advanceTimeBy(5_000)
        assertEquals("Couldn't reach the adapter over classic Bluetooth (read failed)", assertIs<SessionStatus.Reconnecting>(s.state.value.status).why)
        assertEquals(
            "Lost the adapter. Reconnecting… (Couldn't reach the adapter over classic Bluetooth (read failed))",
            LoggerService.statusText(s.state.value),
        )
    }

    // PR 3, section 3: a trigger fired but the van isn't really on (the adapter answers, the van doesn't).
    @Test
    fun anAutoStartWithTheVanOffEndsWithinAboutAMinute() = runTest {
        val s = LoggerSession(
            { FakeVanTransport(backgroundScope, { testScheduler.currentTime }, faults = FaultScript { _, c -> if (c == "0100") Fault.Reply("UNABLE TO CONNECT") else Fault.None }) },
            Drives(), Checkpoints(), { testScheduler.currentTime }, autoStarted = true,
        )
        val run = backgroundScope.async { s.run() }
        advanceTimeBy(120_000)
        assertTrue(run.isCompleted, "gave up well before the 5 minutes a manual start waits")
        assertEquals(EndReason.VAN_OFF, run.await())
    }

    // PR 3: ATLP only when the owner turned it on, and only after 5 minutes with the engine off.
    @Test
    fun theAdapterIsPutToSleepOnlyWhenAskedTo() = runTest {
        for (sleep in listOf(true, false)) {
            val van = FakeVanTransport(backgroundScope, { testScheduler.currentTime }, faults = FaultScript { _, c -> if (c == "010C") Fault.Reply("410C0000") else Fault.None })
            val s = LoggerSession({ van }, Drives(), Checkpoints(), { testScheduler.currentTime }, sleepAdapter = { sleep })
            val run = backgroundScope.async { s.run() }
            advanceTimeBy(330_000)
            assertEquals(EndReason.ENGINE_OFF, run.await())
            assertEquals(sleep, "ATLP" in van.received, "sleep=$sleep")
        }
    }

    // PR 6 soak (section 6): a long drive with bad replies, silences, late answers, four Bluetooth drops and
    // the app killed between checkpoints still ends up as one drive that picks up where it left off.
    @Test
    fun soakGarbageDropsAndAKillStillMakeOneDrive() = runTest {
        val drives = Drives()
        val cps = Checkpoints()
        val rnd = java.util.Random(85)
        val faults = FaultScript { _, c ->
            val x = rnd.nextInt(1000)
            when {
                c.startsWith("AT") -> Fault.None
                x < 20 -> Fault.Reply("CAN ERROR")
                x < 40 -> Fault.Reply("41 0C")
                x < 55 -> Fault.Reply("#@!?\u0000\u00FF")
                x < 70 -> Fault.Silent
                x < 80 -> Fault.Late(4_000)
                else -> Fault.None
            }
        }
        val vans = mutableListOf<FakeVanTransport>()
        val connect: suspend (Int) -> ByteTransport = { FakeVanTransport(backgroundScope, { testScheduler.currentTime }, faults = faults).also { vans += it } }
        var s = session(drives, cps, connect)
        var run = backgroundScope.async { s.run() }
        advanceTimeBy(120_000)
        val start = assertIs<SessionStatus.Recording>(s.state.value.status).since
        repeat(4) {
            advanceTimeBy(240_000)
            vans.last().close()   // Bluetooth dropped
        }
        advanceTimeBy(25_000)
        assertIs<SessionStatus.Recording>(s.state.value.status, "reconnected after every drop")
        // Killed: nothing runs after this, so only the last regular checkpoint survives.
        val lastCheckpoint = cps.cp?.copy()
        run.cancel()
        advanceTimeBy(100)
        cps.cp = lastCheckpoint
        assertNotNull(lastCheckpoint, "a checkpoint was saved during the drive")
        s = session(drives, cps, connect)
        run = backgroundScope.async { s.run() }
        advanceTimeBy(60_000)
        val again = assertIs<SessionStatus.Recording>(s.state.value.status)
        assertEquals(start, again.since, "the same drive carried on after the kill")
        assertTrue(drives.saved.isEmpty(), "no extra drives were split off: ${drives.saved.size}")
        assertTrue(again.gapSec < 240, "time missed stays small: ${again.gapSec} s")
        assertTrue(vans.size >= 6, "connected again after each drop and the kill: ${vans.size}")
        run.cancel()
    }
}
