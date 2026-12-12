package io.github.krunalsanghavi.myvan.core.model

import kotlinx.serialization.Serializable

/**
 * One saved drive, with the same fields `endDrive` in index.html writes to `odx:drives`, so backups and
 * cloud sync stay compatible. A null field means "not measured on this drive". [gapSec] and [partial]
 * are left out when nothing was missed, as in the JS.
 */
@Serializable
data class DriveSummary(
    val t: Long,
    val dur: Int,
    val ltft1: Double?, val ltft2: Double?, val stft1: Double?, val stft2: Double?,
    val mafIdle: Double?, val rpmIdle: Double?, val rpmSd: Double?,
    val restV: Double?, val crankV: Double?, val runV: Double?,
    val warmup: Double?, val maxEct: Double?,
    val o2sd1: Double?, val o2sd2: Double?,
    val mis: List<Int?>?,
    val km: Double?, val fuelL: Double?, val idleSec: Int?, val cost: Double?,
    val gapSec: Int? = null,
    val partial: Boolean? = null,
)
