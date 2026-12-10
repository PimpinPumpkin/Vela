package app.vela.core.location

import app.vela.core.model.LatLng

/**
 * Where a drive starts from, for the replan when Start is pressed away from the route and for the
 * opener when the car is already rolling ([app.vela.core.nav.NavSession.start]): a fix only when
 * it is fresh and good, and its course only while the car moves. The phone takes its live fix
 * through the same limits; the car screen takes the system's last fixes ([LocationProvider.startFix]).
 */
object StartFix {
    /** A fix this good or better... */
    const val MAX_ACC_M = 50f
    /** ...and this recent: the phone grays its dot after as long with no fix. */
    const val MAX_AGE_MS = 12_000L
    /** Its course counts only at this speed or more. */
    const val COURSE_MIN_MPS = 3f

    /** One provider's last fix: [ageMs] old, its accuracy, speed and bearing when it has them. */
    data class Candidate(val at: LatLng, val accuracyM: Float?, val ageMs: Long, val speedMps: Float?, val bearingDeg: Float?)

    /** Where the drive starts, and the car's course when it is moving. */
    data class Fix(val at: LatLng, val courseDeg: Double?)

    /** The newest of [candidates] that is fresh and good, or null: a coarse network fix newer than a
     *  good GPS fix loses to it, and a fix from a previous session is none. */
    fun pick(candidates: List<Candidate>): Fix? = candidates
        .filter { c -> c.ageMs in 0..MAX_AGE_MS && (c.accuracyM ?: 0f) <= MAX_ACC_M }
        .minByOrNull { it.ageMs }
        ?.let { c -> Fix(c.at, course(c.bearingDeg, c.speedMps)) }

    /** [bearingDeg] when [speedMps] is [COURSE_MIN_MPS] or more. */
    fun course(bearingDeg: Float?, speedMps: Float?): Double? =
        bearingDeg?.toDouble()?.takeIf { (speedMps ?: 0f) >= COURSE_MIN_MPS }
}
