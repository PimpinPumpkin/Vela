package app.vela.core.data.google

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore

/**
 * How much the nearby-places fan-out asks Google (SPEC 5.4), as the fleet runs it: compiled
 * defaults, each overridable from the signed calibration's `tuning` map (SPEC 11) and clamped. A
 * dial that is not a finite number is the default.
 */
object FanoutDials {
    /** The full fan-out. */
    const val MAX_TERMS = 15

    /** The order a cap keeps terms in. School and park come right after "places": while Google
     *  draws the places, the basemap's own icons are hidden, so nothing else shows schools and
     *  parks. Any cap of 3 or more keeps them. A cap of 8 keeps the lean set. */
    val KEEP_ORDER = listOf(
        "places", "school", "park", "restaurants", "coffee", "stores", "grocery store", "gas station",
        "shopping", "services", "beauty salon", "fast food", "gym", "bar", "pharmacy",
    )

    private fun Calibration.dial(key: String, def: Double): Double = tune(key, def).takeIf { it.isFinite() } ?: def

    /** At most this many category searches per fan-out. Dial `ambientTerms`, 1 to 15. */
    fun termCap(c: Calibration = CalibrationStore.latest): Int = c.dial("ambientTerms", MAX_TERMS.toDouble()).toInt().coerceIn(1, MAX_TERMS)

    /** [base] cut to [termCap] terms, chosen by [KEEP_ORDER] and asked in [base]'s own order. */
    fun terms(base: List<String>, c: Calibration = CalibrationStore.latest): List<String> {
        val cap = termCap(c)
        if (base.size <= cap) return base
        val rank = { t: String -> KEEP_ORDER.indexOf(t).let { if (it < 0) Int.MAX_VALUE else it } }
        val keep = base.sortedBy(rank).take(cap).toSet()
        return base.filter { it in keep }
    }

    /** The one refetch of a cold session's stripped pool. Dial `ambientSlimRefetch`, 0 turns it off. */
    fun slimRefetch(c: Calibration = CalibrationStore.latest): Boolean = c.dial("ambientSlimRefetch", 1.0) >= 0.5
}
