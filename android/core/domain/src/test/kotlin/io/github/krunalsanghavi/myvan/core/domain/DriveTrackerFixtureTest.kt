package io.github.krunalsanghavi.myvan.core.domain

import io.github.krunalsanghavi.myvan.core.model.DriveSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Replays the seeded drives from `drives.json` (recorded from index.html) and compares what gets saved. */
class DriveTrackerFixtureTest {
    private val fixtures = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/fixtures/drives.json")!!.bufferedReader().use { it.readText() },
    ).jsonArray

    @Test
    fun savesTheSameDrivesAsTheJs() {
        assertTrue(fixtures.isNotEmpty())
        for (f in fixtures) {
            val name = f.jsonObject.getValue("name").jsonPrimitive.content
            val saved = mutableListOf<DriveSummary>()
            val tracker = DriveTracker({ saved += it }, { 3.49 / Fuel.L_PER_GAL })
            for (tick in f.jsonObject.getValue("inputs").jsonArray) {
                val t = tick.jsonObject.getValue("t").jsonPrimitive.long
                val v = tick.jsonObject["v"]
                if (v is JsonObject) tracker.onReadings(v.mapValues { it.value.jsonPrimitive.doubleOrNull!! }, t)
                tracker.tick(t)
            }
            val expected = f.jsonObject.getValue("saved").jsonArray
            assertEquals(expected.size, saved.size, "$name: number of drives saved")
            val json = Json { explicitNulls = true }
            for ((i, s) in saved.withIndex()) sameJson(name, expected[i], json.encodeToJsonElement(s))
        }
    }

    /** Field by field, numbers compared as numbers (the JS writes 1 where Kotlin writes 1.0). */
    private fun sameJson(name: String, js: JsonElement, kt: JsonElement) {
        val a = js.jsonObject
        val b = kt as JsonObject
        assertEquals(a.keys.sorted(), b.keys.sorted(), "$name: fields")
        for ((k, x) in a) {
            val y = b[k] ?: fail("$name: $k missing")
            when {
                x is JsonNull || y is JsonNull -> assertEquals(x is JsonNull, y is JsonNull, "$name: $k is $x in JS, $y in Kotlin")
                x is JsonArray -> assertEquals(x.toString(), y.toString(), "$name: $k")
                x.jsonPrimitive.doubleOrNull != null -> assertEquals(x.jsonPrimitive.doubleOrNull, y.jsonPrimitive.doubleOrNull, "$name: $k")
                else -> assertEquals(x.jsonPrimitive.content, y.jsonPrimitive.content, "$name: $k")
            }
        }
    }
}
