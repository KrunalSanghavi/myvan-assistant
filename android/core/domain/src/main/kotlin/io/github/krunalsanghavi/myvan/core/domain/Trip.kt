package io.github.krunalsanghavi.myvan.core.domain

import kotlinx.serialization.Serializable

/** Fuel and distance for one trip, estimated from airflow. Port of `newTrip`/`tripStep`. Internally km, liters, seconds. */
@Serializable
data class Trip(
    var sec: Double = 0.0,
    var km: Double = 0.0,
    var fuelL: Double = 0.0,
    var idleSec: Double = 0.0,
    /** True once any airflow reading came in, so fuel figures mean something. */
    var maf: Boolean = false,
)

object Fuel {
    const val STOICH = 14.7
    const val GAS_G_PER_L = 745.0
    const val L_PER_GAL = 3.78541
    const val KM_PER_MI = 1.609344

    /** Grams of fuel a second from airflow, correcting for the measured mixture when it is believable. */
    fun gramsPerSec(maf: Double?, lambda: Double?): Double =
        if (maf != null && maf > 0) maf / (STOICH * (if (lambda != null && lambda > 0.5 && lambda < 1.5) lambda else 1.0)) else 0.0
}

internal fun Trip.step(maf: Double?, lambda: Double?, speed: Double?, dtIn: Double) {
    if (!(dtIn > 0)) return
    val dt = minOf(dtIn, 5.0)   // a gap in readings shouldn't count as minutes of driving
    val sp = if (speed != null && speed > 0) speed else 0.0
    sec += dt
    km += sp * dt / 3600
    if (maf != null) {
        this.maf = true
        fuelL += Fuel.gramsPerSec(maf, lambda) * dt / Fuel.GAS_G_PER_L
    }
    if (sp < 2) idleSec += dt
}
