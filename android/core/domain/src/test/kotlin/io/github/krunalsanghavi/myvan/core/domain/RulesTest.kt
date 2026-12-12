package io.github.krunalsanghavi.myvan.core.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RulesTest {
    private val cases = Json.parseToJsonElement(javaClass.getResourceAsStream("/fixtures/rules.json")!!.bufferedReader().use { it.readText() }).jsonArray

    @Test
    fun everyRuleMatchesTheWebApp() {
        assertTrue(cases.size >= 15)
        for (c in cases) {
            val o = c.jsonObject
            val name = o.getValue("name").jsonPrimitive.content
            val v = o.getValue("V").jsonObject.mapValues { it.value.jsonPrimitive.double }
            val got = Rules.evaluate(v, o.getValue("fuelSamples").jsonPrimitive.int)
            val want = o.getValue("alerts").jsonArray.map { it.jsonObject }
            assertEquals(want.map { it.getValue("id").jsonPrimitive.content }, got.map { it.id }, name)
            for ((w, g) in want.zip(got)) {
                assertEquals(w.getValue("level").jsonPrimitive.content, g.level, name)
                assertEquals(w.getValue("title").jsonPrimitive.content, g.title, name)
                assertEquals(w.getValue("detail").jsonPrimitive.content, g.detail, name)
                assertEquals(w.getValue("guide").jsonPrimitive.content, g.guide, name)
                assertEquals(w.getValue("keys").jsonArray.map { it.jsonPrimitive.content }, g.keys, name)
            }
            assertEquals(o.getValue("speech").jsonArray.map { it.jsonPrimitive.content }, got.map(SpokenAlerts::speech), name)
        }
    }

    private val hot = Alert("ect_hot", false, "Coolant running hot", "", "OVERHEAT", listOf("ect"))
    private val over = hot.copy(crit = true, title = "Engine is overheating")

    @Test
    fun anAlertIsSaidOnceThenAgainOnlyAfterFiveMinutesGone() {
        val s = SpokenAlerts()
        assertEquals(1, s.due(listOf(hot), SpokenAlerts.Mode.ALL, 0).size)
        assertTrue(s.due(listOf(hot), SpokenAlerts.Mode.ALL, 10 * 60_000).isEmpty(), "still active: no repeat for a warning")
        s.due(emptyList(), SpokenAlerts.Mode.ALL, 10 * 60_000 + 1)
        assertTrue(s.due(listOf(hot), SpokenAlerts.Mode.ALL, 10 * 60_000 + 2).isEmpty() == false, "gone more than 5 minutes since last said")
        val t = SpokenAlerts()
        t.due(listOf(hot), SpokenAlerts.Mode.ALL, 0)
        t.due(emptyList(), SpokenAlerts.Mode.ALL, 1000)
        assertTrue(t.due(listOf(hot), SpokenAlerts.Mode.ALL, 60_000).isEmpty(), "back within 5 minutes: quiet")
    }

    @Test
    fun aCriticalAlertRepeatsEveryTwoMinutesAndModesFilter() {
        val s = SpokenAlerts()
        assertTrue(SpokenAlerts.speech(s.due(listOf(hot, over), SpokenAlerts.Mode.CRITICAL, 0).single()).startsWith("Critical. Engine is overheating."))
        assertTrue(s.due(listOf(over), SpokenAlerts.Mode.CRITICAL, 119_000).isEmpty())
        assertEquals(1, s.due(listOf(over), SpokenAlerts.Mode.CRITICAL, 121_000).size)
        assertTrue(SpokenAlerts().due(listOf(over), SpokenAlerts.Mode.OFF, 0).isEmpty())
        assertEquals("Warning. Long-term trim minus 12.5 percent at 13.9 volts and 700 R P M, 180 degrees.", SpokenAlerts.speech(hot.copy(title = "Long-term trim −12.5 % at 13.9 V and 700 rpm, 180 °F")))
    }

    @Test
    fun theDriveScreenAppearsWhenMovingAndWaitsAtARedLight() {
        val g = MotionGate()
        assertFalse(g.update(3.0, 0))
        assertTrue(g.update(6.0, 1000))
        assertTrue(g.update(0.0, 2000))
        assertTrue(g.update(0.0, 11_000), "stopped 9 s")
        assertTrue(g.update(8.0, 11_500))
        assertTrue(g.update(0.0, 12_000))
        assertFalse(g.update(0.0, 22_000), "stopped 10 s")
        assertFalse(g.update(null, 23_000))
    }
}
