package io.github.krunalsanghavi.myvan.core.domain

import io.github.krunalsanghavi.myvan.core.model.DriveSummary
import io.github.krunalsanghavi.myvan.core.model.Reading
import kotlinx.serialization.Serializable

/**
 * The drive in progress, as `state.drive` in index.html. Saved as the checkpoint every 30 seconds,
 * so a killed app or a long Bluetooth drop loses at most that much.
 */
@Serializable
data class ActiveDrive(
    val start: Long,
    val ectStart: Double?,
    val preV: Double?,
    val crankMin: Double?,
    val idle: MutableMap<String, MutableList<Double>> = IDLE_KEYS.associateWith { mutableListOf<Double>() }.toMutableMap(),
    val run: MutableList<Double> = mutableListOf(),
    val c1: MutableList<Double> = mutableListOf(),
    val c2: MutableList<Double> = mutableListOf(),
    var warmup: Double? = null,
    var maxEct: Double? = null,
    val trip: Trip = Trip(),
    var lastT: Long? = null,
    var lastSeen: Long,
    var gapSec: Double = 0.0,
    var offSince: Long? = null,
) {
    companion object {
        internal val IDLE_KEYS = listOf("ltft1", "ltft2", "stft1", "stft2", "maf", "rpm")
    }
}

/**
 * Port of `trackDrive` and `endDrive` in index.html. A golden fixture (`drives.json`) replays seeded
 * drives through both and checks the saved summaries match: run `npm run fixtures` after changing either.
 *
 * Feed readings with [onReading], then call [tick] (the JS calls `trackDrive` after each poll cycle).
 * A drive starts when the engine runs (over 400 rpm), ends after 20 seconds off, and is kept only
 * if it lasted 2 minutes. Time with no new readings over 10 seconds is counted as a gap, not guessed.
 *
 * @param onSaved gets each drive worth keeping.
 * @param fuelPricePerL the owner's fuel price, for the trip cost.
 */
class DriveTracker(
    private val onSaved: (DriveSummary) -> Unit,
    private val fuelPricePerL: () -> Double? = { null },
    private val resumeMs: Long = 300_000,
) {
    private val v = HashMap<String, Double>()
    private val vt = HashMap<String, Long>()
    private val offV = ArrayList<Pair<Long, Double>>()

    /** The drive in progress, or null. */
    var drive: ActiveDrive? = null
        private set

    /** The trip of the last drive that ended, for showing after it. */
    var lastTrip: Trip? = null
        private set

    /** A checkpoint from before a restart: picked up by the next drive if recent, otherwise saved as it was. */
    var pending: ActiveDrive? = null

    /** The latest value for [key], if any came in. */
    fun value(key: String): Double? = v[key]

    val engineRunning: Boolean get() = (v["rpm"] ?: 0.0) > 400

    fun onReading(r: Reading) {
        v[r.key] = r.value
        vt[r.key] = r.atMillis
    }

    fun onReadings(values: Map<String, Double>, at: Long) {
        for ((k, x) in values) onReading(Reading(k, x, at))
    }

    /** Port of `trackDrive`. */
    fun tick(now: Long) {
        drive?.let { d ->
            val fresh = maxOf(0L, vt.values.maxOrNull() ?: 0L)
            if (fresh <= d.lastSeen) return   // nothing new came in: old readings aren't more driving
            noteGap(d, fresh)
        }
        if (!engineRunning) {
            v["batt"]?.let { b ->
                offV.removeAll { now - it.first >= 90_000 }
                offV += now to b
            }
            val d = drive ?: return
            d.lastT = null
            val since = d.offSince ?: now.also { d.offSince = it }
            if (now - since > 20_000) endDrive(d, now)
            return
        }
        if (drive == null) {
            pending?.let { cp ->
                pending = null
                if (now - cp.lastSeen < resumeMs) {
                    drive = cp   // the same drive, after a short break
                    noteGap(cp, now)
                } else {
                    endDrive(cp, cp.lastSeen)
                }
            }
        }
        if (drive == null) {
            val rest = offV.filter { now - it.first > 8_000 }.map { it.second }
            val crank = offV.filter { now - it.first <= 8_000 }.map { it.second }
            drive = ActiveDrive(start = now, ectStart = v["ect"], preV = median(rest), crankMin = crank.minOrNull(), lastSeen = now)
            offV.clear()
        }
        val d = drive!!
        d.offSince = null
        d.trip.step(v["maf"], v["lambda"], v["speed"], d.lastT?.let { (now - it) / 1000.0 } ?: 0.0)
        d.lastT = now
        val rt = (now - d.start) / 1000.0
        val ect = v["ect"]
        val ectStart = d.ectStart
        if (d.warmup == null && ectStart != null && ectStart < 40 && ect != null && ect >= 80) d.warmup = rt
        if (ect != null) d.maxEct = d.maxEct?.let { maxOf(it, ect) } ?: ect
        val speed = v["speed"]
        val tps = v["tps"]
        val warm = ect != null && ect >= 77
        val idle = (speed ?: 0.0) < 2 && (tps == null || tps < 22)
        if (warm && idle) for (k in ActiveDrive.IDLE_KEYS) capPush(d.idle.getOrPut(k) { mutableListOf() }, v[k])
        if (rt > 60) capPush(d.run, v["batt"])
        if (warm && speed != null && speed > 55 && speed < 125) {
            capPush(d.c1, v["o2b1s2"])
            capPush(d.c2, v["o2b2s2"])
        }
    }

    /** Ends [d] at [end]: the drive in progress, or a checkpoint that never resumed (ended when last seen). */
    fun endDrive(d: ActiveDrive, end: Long) {
        if (d === drive) drive = null
        lastTrip = d.trip
        val dur = (end - d.start) / 1000.0
        if (dur < 120) return
        val ppl = fuelPricePerL()
        val t = d.trip
        fun im(k: String): Double? = d.idle[k]?.takeIf { it.size >= 20 }?.let { mean(it) }
        val rpm = d.idle["rpm"].orEmpty()
        onSaved(
            DriveSummary(
                t = d.start, dur = jsRound(dur),
                ltft1 = rnd(im("ltft1"), 1), ltft2 = rnd(im("ltft2"), 1), stft1 = rnd(im("stft1"), 1), stft2 = rnd(im("stft2"), 1),
                mafIdle = rnd(im("maf"), 2), rpmIdle = rnd(im("rpm"), 0), rpmSd = if (rpm.size >= 20) rnd(stdev(rpm), 1) else null,
                restV = rnd(d.preV, 2), crankV = rnd(d.crankMin, 2), runV = rnd(mean(d.run), 2),
                warmup = rnd(d.warmup, 0), maxEct = rnd(d.maxEct, 1),
                o2sd1 = rnd(stdev(d.c1), 3), o2sd2 = rnd(stdev(d.c2), 3),
                mis = null,   // misfire counters (mode 06) come with the Garage screens
                km = rnd(t.km, 2), fuelL = if (t.maf) rnd(t.fuelL, 3) else null, idleSec = jsRound(t.idleSec),
                cost = if (t.maf && ppl != null && ppl != 0.0) rnd(t.fuelL * ppl, 2) else null,
                gapSec = if (d.gapSec >= 1) jsRound(d.gapSec) else null,
                partial = if (d.gapSec >= 1) true else null,
            ),
        )
    }

    /** Port of `noteGap`: time with no readings is counted, not guessed. */
    private fun noteGap(d: ActiveDrive, now: Long) {
        if (now - d.lastSeen > 10_000) {
            d.gapSec += (now - d.lastSeen) / 1000.0
            d.lastT = null
        }
        d.lastSeen = now
    }
}
