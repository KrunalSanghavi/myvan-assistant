package io.github.krunalsanghavi.myvan.core.sync

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncEngineTest {
    private fun drive(t: Long) = buildJsonObject { put("t", t); put("dur", 300) }

    private class Phone(var copy: SyncCopy) : LocalData {
        override suspend fun snapshot() = copy
        override suspend fun apply(merged: SyncCopy, before: SyncCopy): Int {
            copy = merged
            return (merged.data["drives"] as? JsonArray).orEmpty().size - (before.data["drives"] as? JsonArray).orEmpty().size
        }
    }

    private class FakeDrive(var text: String? = null) : Cloud {
        var rev = 0
        var writes = 0
        /** Another device writes once, between this phone's read and its write. */
        var raceWith: (() -> String)? = null
        override suspend fun read() = Cloud.File(if (text == null) null else "f", rev.toString(), text)
        override suspend fun revision(id: String): String {
            raceWith?.let { text = it(); rev++; raceWith = null }
            return rev.toString()
        }
        override suspend fun write(id: String?, text: String) { this.text = text; rev++; writes++ }
    }

    private fun engine(phone: Phone, cloud: Cloud, pass: String? = null) = SyncEngine(phone, cloud, { pass }, "test", { 0L })

    private fun drivesIn(text: String?, pass: String? = null): List<JsonElement> = SyncFormat.open(text!!, pass).data["drives"]!!.jsonArray

    @Test
    fun theFirstSyncCreatesTheFileAndASecondChangesNothing() = runTest {
        val phone = Phone(SyncCopy(mapOf("drives" to JsonArray(listOf(drive(1)))), mapOf("drives" to 5L)))
        val cloud = FakeDrive()
        assertTrue(engine(phone, cloud).sync().wrote)
        assertEquals(1, drivesIn(cloud.text).size)
        assertFalse(engine(phone, cloud).sync().wrote)
        assertEquals(1, cloud.writes)
    }

    @Test
    fun drivesFromTheLaptopArriveAndThePhonesGoUp() = runTest {
        val laptop = SyncCopy(mapOf("drives" to JsonArray(listOf(drive(1), drive(2))), "theme" to JsonPrimitive("dark")), mapOf("drives" to 9L))
        val cloud = FakeDrive(SyncFormat.seal(laptop, null, "web", "now"))
        val phone = Phone(SyncCopy(mapOf("drives" to JsonArray(listOf(drive(3)))), mapOf("drives" to 10L)))
        val r = engine(phone, cloud).sync()
        assertEquals(2, r.drivesAdded)
        assertEquals(3, drivesIn(cloud.text).size)
        assertFalse("theme" in phone.copy.data, "display settings stay per device")
    }

    @Test
    fun aDeviceWritingMeanwhileIsMergedNotOverwritten() = runTest {
        val cloud = FakeDrive(SyncFormat.seal(SyncCopy(mapOf("drives" to JsonArray(listOf(drive(1))))), null, "web", "now"))
        cloud.raceWith = { SyncFormat.seal(SyncCopy(mapOf("drives" to JsonArray(listOf(drive(1), drive(2))))), null, "web", "later") }
        val phone = Phone(SyncCopy(mapOf("drives" to JsonArray(listOf(drive(3)))), mapOf("drives" to 10L)))
        engine(phone, cloud).sync()
        assertEquals(listOf(1L, 2L, 3L), drivesIn(cloud.text).map { (it as kotlinx.serialization.json.JsonObject)["t"].toString().toLong() })
    }

    @Test
    fun withAPassphraseOnlyScrambledDataLeavesThePhone() = runTest {
        val cloud = FakeDrive()
        engine(Phone(SyncCopy(mapOf("vin" to JsonPrimitive("5FNRL6H9XJB000001")))), cloud, pass = "a passphrase").sync()
        assertFalse("5FNRL6H9XJB000001" in cloud.text!!)
        assertEquals(JsonPrimitive("5FNRL6H9XJB000001"), SyncFormat.open(cloud.text!!, "a passphrase").data["vin"])
    }

    @Test
    fun onlyApprovedHostsCanBeCalled() {
        ApprovedHosts.check(java.net.URL("https://www.googleapis.com/drive/v3/about"))
        for (u in listOf("https://example.com/", "http://www.googleapis.com/", "https://api.nhtsa.gov/")) {
            kotlin.test.assertFailsWith<IllegalArgumentException> { ApprovedHosts.check(java.net.URL(u)) }
        }
    }
}
