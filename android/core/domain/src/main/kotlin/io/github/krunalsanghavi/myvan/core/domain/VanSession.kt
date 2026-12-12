package io.github.krunalsanghavi.myvan.core.domain

import kotlinx.coroutines.flow.StateFlow

/** Where the logger is. Screens turn this into words; nothing here is Android or Bluetooth. */
sealed interface SessionStatus {
    /** Not running. [message] says why it last stopped, if it did. */
    data class Idle(val message: String? = null) : SessionStatus
    data object Connecting : SessionStatus
    /** Connected; no drive yet (engine off). */
    data object WaitingForEngine : SessionStatus
    data class Recording(val since: Long, val gapSec: Double) : SessionStatus
    /** The connection dropped; trying again. The drive stays open for up to 5 minutes. [why]: the last problem, in plain words. */
    data class Reconnecting(val since: Long, val why: String? = null) : SessionStatus
}

data class SessionState(
    val status: SessionStatus = SessionStatus.Idle(),
    /** Latest metric values by key (`speed`, `rpm`, `ect`, `batt`, …). */
    val values: Map<String, Double> = emptyMap(),
    val demo: Boolean = false,
    /** Alerts from the latest readings (`Rules`), worst first as the web app lists them. */
    val alerts: List<Alert> = emptyList(),
)

/** The van as the screens see it (section A): features never touch the adapter themselves. */
interface VanSession {
    val state: StateFlow<SessionState>
    fun start(demo: Boolean)
    fun stop()
}
