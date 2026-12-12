package io.github.krunalsanghavi.myvan.core.domain

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.sqrt

// Ports of the small helpers in index.html. Same order of operations, so results match the JS exactly.

internal fun mean(a: List<Double>?): Double? {
    if (a.isNullOrEmpty()) return null
    var s = 0.0
    for (x in a) s += x
    return s / a.size
}

internal fun median(a: List<Double>?): Double? {
    if (a.isNullOrEmpty()) return null
    val s = a.sorted()
    val m = s.size shr 1
    return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
}

/** Null under 8 values, as in the JS. */
internal fun stdev(a: List<Double>?): Double? {
    if (a == null || a.size < 8) return null
    val m = mean(a)!!
    return sqrt(mean(a.map { (it - m) * (it - m) })!!)
}

/** `+v.toFixed(d)`: rounds the exact binary value, halves away from zero. */
internal fun rnd(v: Double?, d: Int): Double? =
    if (v == null || v.isNaN() || v.isInfinite()) null else BigDecimal(v).setScale(d, RoundingMode.HALF_UP).toDouble()

/** `Math.round`: halves go up. */
internal fun jsRound(v: Double): Int = Math.round(v).toInt()

/** Keeps the last 3000 values, skipping missing ones (`capPush`). */
internal fun capPush(a: MutableList<Double>, v: Double?) {
    if (v == null) return
    a += v
    if (a.size > 3000) a.removeAt(0)
}
