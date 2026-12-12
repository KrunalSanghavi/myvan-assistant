package io.github.krunalsanghavi.myvan.core.domain

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.floor

/** One active alert, as the web app's `evalRules` makes it. */
data class Alert(val id: String, val crit: Boolean, val title: String, val detail: String, val guide: String, val keys: List<String>) {
    val level get() = if (crit) "crit" else "warn"
}

/**
 * Port of `evalRules` (index.html, "rules"), in US units like the van phone's screens. Golden fixtures
 * (`rules.json`, `npm run fixtures`) check every rule, its words and its rounding against the JS.
 */
object Rules {
    /**
     * [v]: latest metric values by key, with fuel already smoothed. [fuelSamples]: readings behind that
     * fuel value. [odyssey]: the Odyssey-only idle ranges apply. [connected]: battery rules with the engine off.
     */
    fun evaluate(v: Map<String, Double>, fuelSamples: Int, odyssey: Boolean = true, connected: Boolean = true): List<Alert> {
        val out = ArrayList<Alert>()
        fun push(id: String, crit: Boolean, title: String, detail: String, guide: String, vararg keys: String) =
            out.add(Alert(id, crit, title, detail, guide, keys.toList()))
        val rpm = v["rpm"]
        val ect = v["ect"]
        val run = rpm != null && rpm > 400
        val tps = v["tps"]
        val idle = run && (v["speed"] ?: 0.0) < 2 && (tps == null || tps < 22)
        val warm = ect != null && ect >= 77
        if (ect != null) {
            if (ect <= -39) push("ect_open", false, "Coolant sensor reading −40°", "That reading usually means an open circuit, not a real temperature.", "P0118", "ect")
            else if (ect >= 116) push("ect_hot", true, "Engine is overheating", "Coolant is at ${fmt("ect", ect)}. Pull over safely and turn the engine off.", "OVERHEAT", "ect")
            else if (ect >= 110) push("ect_hot", false, "Coolant running hot", "Coolant is at ${fmt("ect", ect)}, above the normal range of ${normalText("ect")}.", "OVERHEAT", "ect")
            val runtime = v["runtime"]
            if (run && runtime != null && runtime > 900 && ect < 71 && ect > -39) {
                push("ect_low", false, "Engine isn't reaching operating temperature", "Coolant is ${fmt("ect", ect)} after ${num("runtime", runtime)} of running. A thermostat stuck open is the usual cause.", "P0128", "ect", "iat", "amb")
            }
        }
        v["iat"]?.let { if (it <= -39) push("iat_open", false, "Intake air sensor reading −40°", "That reading usually means the sensor circuit is open.", "P0113", "iat") }
        if (run && warm) for (b in 1..2) {
            val l = v["ltft$b"]
            val s = v["stft$b"]
            if (l != null && abs(l) >= 10) {
                val lean = l > 0
                push(
                    "ltft$b", abs(l) >= 20, "Bank $b running ${if (lean) "lean" else "rich"}",
                    "Long-term fuel trim is ${fmt("ltft$b", l)}. The computer is ${if (lean) "adding" else "removing"} fuel to compensate. Normal is within ±10%.",
                    if (lean) (if (b == 1) "P0171" else "P0174") else (if (b == 1) "P0172" else "P0175"), "ltft$b", "stft$b",
                )
            }
            if (s != null && abs(s) >= 20) {
                push("stft$b", false, "Bank $b short-term trim at its limit", "Short-term fuel trim is ${fmt("stft$b", s)}.", if (s > 0) (if (b == 1) "P0171" else "P0174") else (if (b == 1) "P0172" else "P0175"), "stft$b")
            }
        }
        if (idle && warm && odyssey && rpm != null && (rpm < 550 || rpm > 950)) {
            push("idle", false, if (rpm < 550) "Idle speed low" else "Idle speed high", "Warm idle is ${fmt("rpm", rpm)}. Normal is ${normalText("rpm")}.", if (rpm < 550) "P0506" else "P0507", "rpm")
        }
        val maf = v["maf"]
        if (idle && warm && odyssey && maf != null && (maf < 2 || maf > 7)) {
            push("maf", false, "Airflow at idle out of range", "Mass airflow is ${fmt("maf", maf)} at warm idle. About 3–5 g/s is typical.", "P0101", "maf")
        }
        val volts = v["batt"] ?: v["ecuv"]
        val vk = if (v["batt"] != null) "batt" else "ecuv"
        if (volts != null) {
            val f = fmt(vk, volts)
            if (run) {
                if (volts < 12.0) push("volt", true, "Charging voltage low", "$f with the engine running. The alternator may not be charging.", "P0562", vk)
                else if (volts < 12.4) push("volt", false, "Charging voltage on the low side", "$f with the engine running.", "P0562", vk)
                if (volts > 15.2) push("volth", true, "Charging voltage too high", "$f. Overcharging can damage the battery.", "P0563", vk)
                else if (volts > 14.9) push("volth", false, "Charging voltage high", "$f with the engine running.", "P0563", vk)
            } else if (rpm != null || connected) {
                if (volts < 11.8) push("batt", true, "Battery voltage very low", "$f with the engine off.", "BATT", vk)
                else if (volts < 12.2) push("batt", false, "Battery voltage low", "$f with the engine off.", "BATT", vk)
            }
        }
        for (k in listOf("cat1", "cat2")) v[k]?.let {
            if (it > 1000) push(k, true, "Catalytic converter very hot, bank ${k[3]}", "Estimated at ${fmt(k, it)}.", "CATHOT", k)
            else if (it > 950) push(k, false, "Catalytic converter running hot, bank ${k[3]}", "Estimated at ${fmt(k, it)}.", "CATHOT", k)
        }
        v["oil"]?.let { if (it > 130) push("oil", false, "Oil temperature high", "Oil is at ${fmt("oil", it)}.", "OVERHEAT", "oil") }
        v["fuel"]?.let { if (it < 10 && fuelSamples >= 5) push("fuel", false, "Fuel level low", "${fmt("fuel", it)} in the tank.", "FUEL", "fuel") }
        return out
    }

    // ---- the web app's conv / num / unitOf / fmt / normalText, US units, for the keys the rules use ----

    private enum class K { TEMP, TRIM, VOLT2, GS, RPM, PCT, SEC }

    private val kinds = mapOf(
        "ect" to K.TEMP, "iat" to K.TEMP, "oil" to K.TEMP, "cat1" to K.TEMP, "cat2" to K.TEMP,
        "ltft1" to K.TRIM, "ltft2" to K.TRIM, "stft1" to K.TRIM, "stft2" to K.TRIM,
        "batt" to K.VOLT2, "ecuv" to K.VOLT2, "maf" to K.GS, "rpm" to K.RPM, "fuel" to K.PCT, "runtime" to K.SEC,
    )
    private val normals = mapOf("ect" to Triple(82.0, 104.0, "fully warmed up"), "rpm" to Triple(600.0, 850.0, "warm idle in Park"))

    private fun unit(k: K) = when (k) { K.TEMP -> "°F"; K.TRIM, K.PCT -> "%"; K.VOLT2 -> "V"; K.GS -> "g/s"; K.RPM -> "rpm"; K.SEC -> "" }

    /** `toFixed`: the exact binary value, halves away from zero. */
    private fun fixed(x: Double, places: Int) = BigDecimal(x).setScale(places, RoundingMode.HALF_UP).toPlainString().let { if (it.startsWith("-") && it.trim('-', '0', '.').isEmpty()) it.drop(1) else it }

    /** `Math.round`: halves go up. */
    private fun round(x: Double) = floor(x + 0.5).toLong().toString()

    fun num(key: String, v: Double): String {
        val k = kinds.getValue(key)
        val c = if (k == K.TEMP) v * 9 / 5 + 32 else v
        return when (k) {
            K.TRIM -> (if (c > 0) "+" else "") + fixed(c, 1)
            K.VOLT2, K.GS -> fixed(c, 1)
            K.SEC -> { val m = floor(c / 60).toLong(); val s = round(c % 60).toLong(); "$m:" + s.toString().padStart(2, '0') }
            else -> round(c)
        }
    }

    fun fmt(key: String, v: Double): String = num(key, v) + unit(kinds.getValue(key)).let { if (it.isNotEmpty()) " $it" else it }

    private fun normalText(key: String): String {
        val (lo, hi, note) = normals.getValue(key)
        return "${num(key, lo)}–${num(key, hi)} ${unit(kinds.getValue(key))} ($note)"
    }
}

/**
 * Port of the web app's spoken alerts (`speakAlerts`, `alertSpeech`, `spokenText`): each alert is said once,
 * again only after it has been gone 5 minutes, and a critical one repeats every 2 minutes while it lasts.
 */
class SpokenAlerts {
    enum class Mode { OFF, CRITICAL, ALL;
        companion object { fun of(name: String?) = entries.firstOrNull { it.name.equals(name, true) } ?: OFF }
    }

    private class Said(var at: Long, var active: Boolean)

    private val said = HashMap<String, Said>()

    /** The [active] alerts to say (or post) now. Call on every new set of readings. */
    fun due(active: List<Alert>, mode: Mode, now: Long): List<Alert> {
        val ids = active.map { it.id }.toSet()
        for ((id, s) in said) if (id !in ids) s.active = false
        if (mode == Mode.OFF) return emptyList()
        val out = ArrayList<Alert>()
        for (f in active) {
            if (mode == Mode.CRITICAL && !f.crit) continue
            val s = said[f.id]
            val fresh = s == null || (!s.active && now - s.at > COOLDOWN_MS)
            val repeat = s != null && s.active && f.crit && now - s.at > CRIT_REPEAT_MS
            if (fresh || repeat) { out += f; said[f.id] = Said(now, true) } else s?.active = true
        }
        return out
    }

    fun reset() = said.clear()

    companion object {
        const val COOLDOWN_MS = 5 * 60_000L
        const val CRIT_REPEAT_MS = 2 * 60_000L

        fun speech(f: Alert) = if (f.crit) "Critical. ${spoken(f.title)}. ${spoken(f.detail)}" else "Warning. ${spoken(f.title)}."

        /** Screen text made easy for a voice to read. */
        fun spoken(t: String) = t
            .replace(Regex("""\s?°F"""), " degrees").replace(Regex("""\s?°C"""), " degrees").replace(Regex("""\s?°"""), " degrees")
            .replace(Regex("""(\d)\s?%"""), "$1 percent").replace(Regex("""(\d)\s?V\b"""), "$1 volts").replace(Regex("""(\d)\s?rpm\b"""), "$1 R P M")
            .replace(Regex("""(\d)\s?g/s\b"""), "$1 grams per second").replace("±", "plus or minus ").replace(Regex("""\+(\d)"""), "plus $1")
            .replace(Regex("""[−-](\d)"""), "minus $1")
    }
}

/**
 * When the Drive screen shows (section 5): as soon as the van moves faster than 5 km/h, and until it has
 * been stopped (under 1 km/h) for 10 seconds, so a red light doesn't flip the screen back and forth.
 */
class MotionGate(private val holdMs: Long = 10_000) {
    var moving = false
        private set
    private var stoppedSince: Long? = null

    fun update(speedKmh: Double?, now: Long): Boolean {
        val s = speedKmh ?: 0.0
        when {
            s > 5 -> { moving = true; stoppedSince = null }
            s < 1 && moving -> { val since = stoppedSince ?: now.also { stoppedSince = it }; if (now - since >= holdMs) { moving = false; stoppedSince = null } }
            else -> stoppedSince = null
        }
        return moving
    }
}
