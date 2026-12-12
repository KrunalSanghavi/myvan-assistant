package io.github.krunalsanghavi.myvan.core.domain

import io.github.krunalsanghavi.myvan.core.model.DriveSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DriveTrackerTest {
    private fun drive(tracker: DriveTracker, from: Long, to: Long, rpm: Double = 1500.0) {
        var t = from
        while (t < to) {
            tracker.onReadings(mapOf("rpm" to rpm, "speed" to 50.0, "ect" to 85.0, "batt" to 14.0), t)
            tracker.tick(t)
            t += 1000
        }
    }

    @Test
    fun aRecentCheckpointIsPickedUpByTheNextDrive() {
        val saved = mutableListOf<DriveSummary>()
        val first = DriveTracker({ saved += it })
        drive(first, 0, 200_000)
        val cp = assertNotNull(first.drive)

        val second = DriveTracker({ saved += it })   // the app restarted 60 s later
        second.pending = cp
        drive(second, 260_000, 400_000)
        drive(second, 400_000, 430_000, rpm = 0.0)
        assertEquals(1, saved.size)
        assertEquals(0, saved[0].t, "the same drive carried on")
        assertEquals(61, saved[0].gapSec, "260 s minus last seen at 199 s")
        assertEquals(true, saved[0].partial)
    }

    @Test
    fun anOldCheckpointIsSavedAsItWasLastSeen() {
        val saved = mutableListOf<DriveSummary>()
        val first = DriveTracker({ saved += it })
        drive(first, 0, 200_000)
        val second = DriveTracker({ saved += it })
        second.pending = first.drive
        drive(second, 900_000, 1_000_000)
        assertEquals(1, saved.size)
        assertEquals(0, saved[0].t)
        assertEquals(199, saved[0].dur)
        assertNull(saved[0].gapSec)
        assertNotNull(second.drive)
        assertTrue(second.drive!!.start == 900_000L, "a new drive started")
    }
}
