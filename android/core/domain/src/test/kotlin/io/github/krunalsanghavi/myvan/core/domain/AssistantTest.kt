package io.github.krunalsanghavi.myvan.core.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AssistantTest {
    private val names = Assistant.names("Leo", listOf("Robo", "Captain Van", "Maxwell"))

    @Test
    fun theNameAndAliasesWakeIt() {
        assertEquals(Assistant.Heard("leo", "how's the battery"), Assistant.wake("Hey Leo, how's the battery?", names))
        assertEquals(Assistant.Heard("leo", ""), Assistant.wake("leo", names))
        assertEquals(Assistant.Heard("robo", "what's the coolant"), Assistant.wake("OK Robo what's the coolant", names))
        assertEquals(Assistant.Heard("captain van", "speed"), Assistant.wake("hey captain van speed", names))
        // A long name heard one letter off still counts; a short one must be exact.
        assertEquals("maxwell", Assistant.wake("hey maxwel fuel", names)?.name)
        assertNull(Assistant.wake("hey lee fuel", names))
    }

    @Test
    fun aNameInTheMiddleOfASentenceIsJustTalk() {
        assertNull(Assistant.wake("I told Leo about the battery", names))
        assertNull(Assistant.wake("we are going to see robo later", names))
        assertNull(Assistant.wake("", names))
    }

    @Test
    fun theOwnerCanRenameItAndAddAliases() {
        assertEquals(listOf("buddy", "sparky", "mr van"), Assistant.names("Buddy", Assistant.parseAliases("Sparky, Mr. Van; sparky\n ")))
        assertEquals("buddy", Assistant.wake("hey buddy", Assistant.names("Buddy", emptyList()))?.name)
        assertNull(Assistant.wake("hey leo", Assistant.names("Buddy", emptyList())))
        assertEquals(8, Assistant.parseAliases((1..12).joinToString(",") { "name$it" }).size)
    }

    private val now = 1_000_000_000L
    private fun driving(values: Map<String, Double>, alerts: List<Alert> = emptyList()) =
        SessionState(SessionStatus.Recording(since = now - 24 * 60_000L, gapSec = 0.0), values, alerts = alerts)

    private fun say(q: String, s: SessionState) = (Assistant.answer(q, s, now) as Assistant.Reply.Say).text

    @Test
    fun itAnswersFromTheLiveReadings() {
        val s = driving(mapOf("ect" to 90.0, "batt" to 14.2, "rpm" to 1800.0, "speed" to 72.4, "fuel" to 45.4))
        assertEquals("Coolant is 194 degrees. That's normal.", say("what's the coolant temperature", s))
        assertEquals("Battery is 14.2 volts. It's charging normally.", say("is the battery ok", s))
        assertEquals("Engine speed is 1800 rpm.", say("what's the engine speed", s))
        assertEquals("You're doing 45 miles an hour.", say("how fast am I going", s))
        assertEquals("Fuel is about 45 percent.", say("how much gas", s))
        assertEquals("You've been driving 24 min.", say("how long have I been driving", s))
        assertEquals("No warnings. Everything I'm watching looks normal.", say("how's the van doing", s))
    }

    @Test
    fun itSaysWhatIsWrong() {
        val hot = Alert("hot", true, "Coolant running hot", "", "", listOf("ect"))
        val lean = Alert("lean", false, "Bank 2 running lean", "", "", listOf("ltft2"))
        val s = driving(mapOf("ect" to 112.0, "batt" to 12.6, "rpm" to 900.0), listOf(hot, lean))
        assertEquals("Coolant is 234 degrees. Critical: Coolant running hot.", say("coolant", s))
        assertTrue(say("is the battery ok", s).contains("alternator may not be charging"))
        assertEquals("2 warnings. Coolant running hot. Bank 2 running lean.", say("any warnings", s))
    }

    @Test
    fun deeperQuestionsGoToTheGaragesAsk() {
        val s = driving(mapOf("oil" to 95.0, "fuel" to 40.0, "ect" to 90.0))
        for (q in listOf("When is my oil change due?", "How's my fuel economy?", "What have I spent on maintenance?",
            "What does P0171 mean?", "Why is the engine misfiring?", "Any recalls?")) {
            assertTrue(Assistant.answer(q, s, now) is Assistant.Reply.Ask, q)
        }
        // Without a connection too: the Garage answers from saved data.
        assertTrue(Assistant.answer("when is the next service due", SessionState(), now) is Assistant.Reply.Ask)
        // Live questions stay live.
        assertEquals("Fuel is about 40 percent.", say("how much gas is left", s))
    }

    @Test
    fun theGaragesAnswerIsSaidOrExplained() {
        assertEquals("Oil change due in 800 miles.", Assistant.garageWords(Assistant.GarageAnswer("Oil change due in 800 miles.", "van")))
        assertTrue(Assistant.garageWords(Assistant.GarageAnswer("", "none")).contains("add an AI provider"))
        assertTrue(Assistant.garageWords(null).startsWith("Sorry, I couldn't get an answer"))
        assertTrue(Assistant.garageWords(Assistant.GarageAnswer("", "error")).startsWith("Sorry"))
    }

    @Test
    fun itKnowsWhenItCannotAnswer() {
        assertEquals("I'm not connected to the van right now.", say("battery", SessionState()))
        assertEquals("I don't have a coolant reading yet.", say("coolant", driving(emptyMap())))
        assertEquals(Assistant.Reply.Ask("what's the meaning of life"), Assistant.answer("What's the meaning of life?", driving(emptyMap()), now))
        assertEquals(Assistant.Reply.Listen, Assistant.answer("", driving(emptyMap()), now))
        assertEquals(Assistant.Reply.Hush, Assistant.answer("never mind", driving(emptyMap()), now))
        assertEquals(Assistant.Reply.Hush, Assistant.answer("stop", driving(emptyMap()), now))
    }
}
