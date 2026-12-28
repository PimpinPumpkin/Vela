package app.vela.core.model

import kotlinx.serialization.Serializable

/**
 * The timer on the saved parking spot: the phone alarms at [endsAtMs], with the app closed too.
 * [note] is free text ("Level B2, Zone C"). [alerted] is set once the alarm has been shown, so a
 * restart of the phone does not show it again.
 */
@Serializable
data class ParkingTimer(
    val endsAtMs: Long,
    val startedAtMs: Long = 0L,
    val note: String = "",
    val alerted: Boolean = false,
) {
    /** Whole minutes left at [nowMs], rounded up, so the last minute reads 1. Null once it is over. */
    fun minutesLeft(nowMs: Long): Int? = (endsAtMs - nowMs).takeIf { it > 0 }?.let { ((it + 59_999) / 60_000).toInt() }

    /** [minutes] more, from the end or, when that has passed, from now. */
    fun extended(minutes: Int, nowMs: Long): ParkingTimer =
        copy(endsAtMs = maxOf(endsAtMs, nowMs) + minutes * 60_000L, alerted = false)

    companion object {
        /** The longest timer, in minutes. */
        const val MAX_MIN = 24 * 60

        fun start(minutes: Int, nowMs: Long, note: String = "") =
            ParkingTimer(nowMs + minutes.coerceIn(1, MAX_MIN) * 60_000L, nowMs, note)
    }
}
