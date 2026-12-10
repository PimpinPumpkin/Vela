package app.vela.core.location

/**
 * When [LocationProvider] asks Android's network location (Wi-Fi and cell) beside the GPS. The
 * network provider scans and, on most phones, asks a server, and while the GPS gives good fixes
 * its answers are thrown away: guidance takes GPS fixes only and the dot takes a network fix over
 * a fresh GPS one only when the GPS is worse than [GOOD_M] ([DotFix.network]). So it is asked
 *
 * - before the first good GPS fix, as a fast coarse seed on a cold start or indoors,
 * - and once no good GPS fix has come for [QUIET_MS] (a tunnel, a garage, a building, the GPS
 *   switched off). A phone that cannot use the GPS (no precise grant, no GPS) never has one.
 *
 * It stops once good GPS fixes have come for [SETTLE_MS] without a break, so a GPS whose
 * accuracy hovers around [GOOD_M] does not register and drop it with every fix. A fix with no
 * accuracy counts as good.
 */
class NetworkFixGate {
    private var lastGoodMs = NONE
    private var runStartMs = NONE

    /** The network provider is wanted now: as of the last [onGps] or [update]. */
    var on = true
        private set

    /** A GPS fix arrived, with its accuracy in meters if it has one. True when [on] changed. */
    fun onGps(nowMs: Long, accuracyM: Float?): Boolean {
        if (accuracyM == null || accuracyM <= GOOD_M) {
            if (runStartMs == NONE || nowMs - lastGoodMs >= QUIET_MS) runStartMs = nowMs
            lastGoodMs = nowMs
        } else {
            runStartMs = NONE
        }
        return update(nowMs)
    }

    /** Reads the clock again. True when [on] changed. */
    fun update(nowMs: Long): Boolean {
        val want = when {
            lastGoodMs == NONE || nowMs - lastGoodMs >= QUIET_MS -> true
            on -> runStartMs == NONE || nowMs - runStartMs < SETTLE_MS
            else -> false
        }
        if (want == on) return false
        on = want
        return true
    }

    /** When to call [update] if no GPS fix comes first: the moment the GPS has been quiet for
     *  [QUIET_MS]. Null while [on]: it turns off only on a fix. */
    fun nextCheckMs(): Long? = if (on || lastGoodMs == NONE) null else lastGoodMs + QUIET_MS

    companion object {
        /** No good GPS fix for this long, and the network provider is asked. Over the 2.5 to 3.5 s
         *  some receivers leave between fixes under trees. */
        const val QUIET_MS = 5_000L

        /** Good GPS fixes without a break for this long, and it is let go. */
        const val SETTLE_MS = 5_000L

        /** A GPS fix this accurate or better is good ([DotFix]'s `NETWORK_GPS_POOR_M`). */
        const val GOOD_M = 25f

        private const val NONE = Long.MIN_VALUE
    }
}
