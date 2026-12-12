package io.github.krunalsanghavi.myvan.core.domain

/**
 * The hands-free assistant ("Leo" unless the owner renames it): which words wake it, and what it says back.
 * It answers live questions from the readings itself, with no network. Anything else (maintenance, fuel economy,
 * codes, or questions it doesn't know) goes to the Garage's Ask: its built-in answers first, then the owner's
 * AI provider if one is set up. Nothing here touches the microphone: the logger hands it the words the
 * phone's offline speech-to-text heard.
 */
object Assistant {
    const val DEFAULT_NAME = "Leo"

    /** Lower case, letters, digits and apostrophes only, single spaces. */
    fun normalize(t: String): String = t.lowercase().replace(Regex("[^a-z0-9' ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** The name and its aliases, cleaned, without blanks or repeats. */
    fun names(name: String, aliases: List<String>): List<String> =
        (listOf(name) + aliases).map(::normalize).filter { it.isNotEmpty() }.distinct()

    /** The aliases box: names split on commas, semicolons or new lines (at most 8). */
    fun parseAliases(text: String): List<String> =
        text.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { normalize(it) }.take(8)

    /** A name was heard: which one, and whatever was said after it. */
    data class Heard(val name: String, val question: String)

    private val CALLS = setOf("hey", "hi", "ok", "okay", "hello", "yo")

    /**
     * Finds a name in one stretch of speech: at its start ("Leo, how's the battery") or right after a greeting
     * ("hey Leo …", "OK Leo …"). A name in the middle of a sentence ("I told Leo…") is someone talking, not a call.
     */
    fun wake(heard: String, names: List<String>): Heard? {
        val words = normalize(heard).split(' ').filter { it.isNotEmpty() }
        for (n in names.sortedByDescending { it.length }) {
            val nw = n.split(' ')
            for (i in 0..(words.size - nw.size)) {
                if (i > 1 || (i == 1 && words[0] !in CALLS)) break
                if (nw.indices.all { j -> close(words[i + j], nw[j]) }) return Heard(n, words.drop(i + nw.size).joinToString(" "))
            }
        }
        return null
    }

    // Long names may be heard one letter off ("maxwel" for "maxwell"); short ones must match exactly.
    private fun close(a: String, b: String) = a == b || (b.length >= 5 && edits(a, b) <= 1)

    private fun edits(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1).also { it[0] = i }
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    /** What to do with a question. */
    sealed interface Reply {
        /** Say this. */
        data class Say(val text: String) : Reply
        /** Only the name was heard: ask what, and treat the next thing said as the question. */
        data object Listen : Reply
        /** "Stop", "never mind": be quiet. */
        data object Hush : Reply
        /** Not a live reading: ask the Garage (built-in answers, then the owner's AI provider). */
        data class Ask(val question: String) : Reply
    }

    /** What the Garage's Ask said: the words, and where they came from ("van", an AI provider, "none" with no AI set up, "error"). */
    data class GarageAnswer(val text: String, val from: String)

    /** What to say for a Garage answer, or when there was none. */
    fun garageWords(a: GarageAnswer?): String = when {
        a == null -> "Sorry, I couldn't get an answer just now. $HELP_SHORT"
        a.text.isNotBlank() -> a.text
        a.from == "none" -> "I don't know that one. To answer questions like that, add an AI provider in the Garage, under Tools."
        else -> "Sorry, I couldn't get an answer just now. $HELP_SHORT"
    }

    // Questions about the past, the plan or the meaning of something: the Garage knows these, not the live readings.
    private val DEEPER = arrayOf(
        "change", "due", "service", "maintenance", "economy", "mpg", "mileage", "spent", "spend", "cost", "costs",
        "history", "average", "replace", "recall", "recalls", "mean", "means", "why", "should i", "misfire",
    )

    private fun has(q: String, vararg words: String) = words.any { w -> Regex("\\b${Regex.escape(w)}\\b").containsMatchIn(q) }

    /** The answer to [question] (already without the name), from the session as it is [now]. */
    fun answer(question: String, s: SessionState, now: Long, name: String = DEFAULT_NAME): Reply {
        val q = normalize(question)
        if (q.isEmpty()) return Reply.Listen
        if (has(q, "stop", "never mind", "nevermind", "cancel", "quiet", "shut up", "go to sleep")) return Reply.Hush
        if (has(q, "thank you", "thanks")) return Reply.Say("You're welcome.")
        if (has(q, "help", "what can you do", "what can i ask")) return Reply.Say(HELP)
        if (has(q, *DEEPER)) return Reply.Ask(q)
        val v = s.values
        val live = s.status is SessionStatus.Recording || s.status is SessionStatus.WaitingForEngine
        fun reading(key: String, words: (Double) -> String, missing: String): Reply.Say =
            Reply.Say(if (!live) NOT_CONNECTED else v[key]?.let(words) ?: missing)
        return when {
            has(q, "coolant", "temperature", "temp", "hot", "overheating", "overheat") && !has(q, "oil", "outside", "air") ->
                reading("ect", { c -> "Coolant is ${Format.temp(c)} degrees." + alertFor(s, "ect") }, "I don't have a coolant reading yet.")
            has(q, "oil") -> reading("oil", { c -> "Oil is ${Format.temp(c)} degrees." }, "This van doesn't report oil temperature. Coolant is the one to watch.")
            has(q, "battery", "volts", "voltage", "charging", "alternator") ->
                reading("batt", { b -> "Battery is ${Format.volts(b)} volts. " + batteryWords(b, v["rpm"]) }, "I don't have a battery reading yet.")
            has(q, "rpm", "revs", "engine speed", "rev") -> reading("rpm", { r -> "Engine speed is ${Math.round(r)} rpm." }, "I don't have engine speed yet.")
            has(q, "speed", "how fast", "mph") -> reading("speed", { k -> "You're doing ${Format.speed(k)} miles an hour." }, "I don't have the speed yet.")
            has(q, "fuel", "gas", "tank") -> reading("fuel", { f -> "Fuel is about ${Math.round(f)} percent." }, "This van isn't reporting the fuel level right now.")
            has(q, "how long", "drive time", "driving for", "trip") -> Reply.Say(
                when (val st = s.status) {
                    is SessionStatus.Recording -> "You've been driving ${Format.duration((now - st.since) / 1000.0)}."
                    SessionStatus.WaitingForEngine -> "The engine isn't running, so no drive is being recorded."
                    else -> NOT_CONNECTED
                },
            )
            has(q, "warning", "warnings", "alert", "alerts", "problem", "problems", "wrong", "okay", "ok", "status", "check", "how's the van", "how is the van", "doing", "codes", "light") ->
                Reply.Say(if (!live) NOT_CONNECTED else alertsWords(s.alerts))
            else -> Reply.Ask(q)
        }
    }

    private fun batteryWords(b: Double, rpm: Double?) = when {
        rpm != null && rpm > 400 && b >= 13.2 -> "It's charging normally."
        rpm != null && rpm > 400 -> "That's low for a running engine. The alternator may not be charging."
        b < 12.2 -> "That's low."
        else -> "That's normal with the engine off."
    }

    private fun alertFor(s: SessionState, key: String) =
        s.alerts.firstOrNull { key in it.keys }?.let { " ${if (it.crit) "Critical" else "Warning"}: ${SpokenAlerts.spoken(it.title)}." } ?: " That's normal."

    private fun alertsWords(alerts: List<Alert>): String = when (alerts.size) {
        0 -> "No warnings. Everything I'm watching looks normal."
        1 -> "One warning. ${SpokenAlerts.spoken(alerts[0].title)}."
        else -> "${alerts.size} warnings. " + alerts.take(2).joinToString(" ") { SpokenAlerts.spoken(it.title) + "." } +
            if (alerts.size > 2) " And more on the screen." else ""
    }

    private const val NOT_CONNECTED = "I'm not connected to the van right now."
    private const val HELP_SHORT = "Ask me about coolant, battery, speed, engine speed, fuel, warnings or how long you've been driving."
    private const val HELP = "$HELP_SHORT I can also answer maintenance, fuel economy and code questions, like the Garage's Ask."
}
