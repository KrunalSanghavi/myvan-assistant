package io.github.krunalsanghavi.myvan.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Golden fixtures from the web app's own `mergeSync` and `sealSync` (`npm run fixtures`). */
class SyncFormatFixtureTest {
    private val f = Json.parseToJsonElement(javaClass.getResourceAsStream("/fixtures/sync.json")!!.bufferedReader().use { it.readText() }).jsonObject

    private fun copy(e: JsonElement): SyncCopy {
        val o = e.jsonObject
        fun times(k: String) = o.getValue(k).jsonObject.mapValues { it.value.jsonPrimitive.doubleOrNull!!.toLong() }
        return SyncCopy(o.getValue("data").jsonObject, times("mtimes"), times("tomb"))
    }

    @Test
    fun theSyncableKeysAndFormatMatchTheWebApp() {
        assertEquals(f.getValue("syncable").jsonPrimitive.content, SyncFormat.SYNCABLE.pattern)
        assertEquals(f.getValue("format").jsonPrimitive.int, SyncFormat.FORMAT)
    }

    @Test
    fun mergesTheSameWayAsTheWebApp() {
        val merges = f.getValue("merges").jsonArray
        assertEquals(5, merges.size)
        for ((i, m) in merges.withIndex()) {
            val o = m.jsonObject
            val got = SyncFormat.merge(copy(o.getValue("L")), copy(o.getValue("R")))
            assertEquals(SyncFormat.canon(copy(o.getValue("M"))), SyncFormat.canon(got), "merge $i")
        }
    }

    @Test
    fun opensFilesTheWebAppSealed() {
        for (s in f.getValue("sealed").jsonArray) {
            val o = s.jsonObject
            val pass = o.getValue("pass").jsonPrimitive.content
            val got = SyncFormat.open(o.getValue("text").jsonPrimitive.content, pass)
            assertEquals(pass.isNotEmpty(), got.sealed)
            assertEquals(SyncFormat.canon(copy(o.getValue("body"))), SyncFormat.canon(got))
        }
    }

    @Test
    fun theWrongPassphraseOrNoneIsExplained() {
        val text = f.getValue("sealed").jsonArray[1].jsonObject.getValue("text").jsonPrimitive.content
        val none = assertFailsWith<SyncError> { SyncFormat.open(text, null) }
        assertTrue(none.locked); assertFalse(none.reset)
        val wrong = assertFailsWith<SyncError> { SyncFormat.open(text, "not the passphrase") }
        assertTrue(wrong.locked); assertTrue(wrong.reset)
    }

    @Test
    fun aFileThisPhoneSealsOpensAgainAndMatchesTheWebAppsUnlockedFile() {
        val s = f.getValue("sealed").jsonArray
        val body = copy(s[0].jsonObject.getValue("body"))
        for (pass in listOf("", "correct horse battery")) {
            assertEquals(SyncFormat.canon(body), SyncFormat.canon(SyncFormat.open(SyncFormat.seal(body, pass, "x", "y"), pass)))
        }
        val web = Json.parseToJsonElement(s[0].jsonObject.getValue("text").jsonPrimitive.content).jsonObject
        val mine = Json.parseToJsonElement(SyncFormat.seal(body, "", "fixture", "2026-01-01T00:00:00.000Z")).jsonObject
        assertEquals(SyncFormat.canon(web), SyncFormat.canon(mine))
    }

    @Test
    fun damagedOrNewerFilesAreNotUsed() {
        assertTrue(assertFailsWith<SyncError> { SyncFormat.open("not json", null) }.reset)
        assertTrue(assertFailsWith<SyncError> { SyncFormat.open("""{"app":"other","kind":"sync","data":{}}""", null) }.reset)
        val newer = assertFailsWith<SyncError> { SyncFormat.open("""{"app":"myvan-assistant","kind":"sync","format":2,"data":{}}""", null) }
        assertFalse(newer.reset)
        assertEquals("1", SyncFormat.jsNumber("1.0")); assertEquals("0.0001", SyncFormat.jsNumber("1.0E-4")); assertEquals("3.49", SyncFormat.jsNumber("3.49"))
        assertTrue(JsonObject(emptyMap()).isEmpty())
    }
}
