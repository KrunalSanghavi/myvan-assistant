package io.github.krunalsanghavi.myvan.service.logger

import io.github.krunalsanghavi.myvan.core.domain.ActiveDrive
import io.github.krunalsanghavi.myvan.core.domain.CheckpointStore
import io.github.krunalsanghavi.myvan.core.domain.DriveRepository
import io.github.krunalsanghavi.myvan.core.domain.SessionStatus
import io.github.krunalsanghavi.myvan.core.model.DriveSummary
import io.github.krunalsanghavi.myvan.core.obd.ByteTransport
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
}
