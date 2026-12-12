package io.github.krunalsanghavi.myvan.core.domain

import kotlin.math.roundToInt

/** Display in US units, the web app's default. Internal values stay metric. */
object Format {
    fun distance(km: Double): String = "%.1f mi".format(km / Fuel.KM_PER_MI)

    fun speed(kmh: Double): String = "${(kmh / Fuel.KM_PER_MI).roundToInt()}"

    fun temp(c: Double): String = "${(c * 9 / 5 + 32).roundToInt()}"

    fun volts(v: Double): String = "%.1f".format(v)

    /** `durText` in index.html. */
    fun duration(sec: Double): String {
        val m = jsRound(sec / 60)
        return when {
            m < 1 -> "under 1 min"
            m < 60 -> "$m min"
            else -> "${m / 60} h ${m % 60} min"
        }
    }

    /** Miles per gallon, or null under 0.3 km (`economy` in index.html). */
    fun mpg(km: Double?, fuelL: Double?): String? {
        if (km == null || fuelL == null || km < 0.3 || fuelL <= 0) return null
        return "%.1f mpg".format((km / Fuel.KM_PER_MI) / (fuelL / Fuel.L_PER_GAL))
    }
}
