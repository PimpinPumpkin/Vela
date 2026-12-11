package app.vela.core.nav

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore

/**
 * The spoken guidance rules that can be switched off or retuned from the signed calibration's
 * `tuning` map (SPEC 11.5) without a release. Each number is clamped where it is read.
 *
 * A freeway exit on a drive (SPEC 4.6, Guidance): Google's line about two miles out when the
 * stretch before the exit is long ([NavEngine.earlyLine]), and its first line otherwise at about
 * half a mile ([NavEngine.exitFarM]).
 */
object VoiceDials {
    private fun Calibration.dial(key: String, def: Double): Double = tune(key, def).takeIf { it.isFinite() } ?: def

    /** The two-mile line before a freeway exit. Dial `exitEarly`, a switch, on by default. */
    fun exitEarly(c: Calibration = CalibrationStore.latest): Boolean = c.dial("exitEarly", 1.0) >= 0.5

    /** How far before the exit the two-mile line is said, in meters. Dial `exitEarlyM`, 1600 to 5000. */
    fun exitEarlyM(c: Calibration = CalibrationStore.latest): Double =
        c.dial("exitEarlyM", NavEngine.EXIT_EARLY_M).coerceIn(1600.0, 5000.0)

    /** The shortest stretch from the merge, ramp, fork or keep before an exit (or the route's
     *  start) that has the two-mile line, in meters ([NavEngine.earlyStretch]). Dial
     *  `exitEarlyStretchM`, [exitEarlyM] to 20000. */
    fun exitEarlyStretchM(c: Calibration = CalibrationStore.latest): Double =
        c.dial("exitEarlyStretchM", NavEngine.EXIT_EARLY_STRETCH_M).coerceIn(exitEarlyM(c), 20_000.0)

    /** The slowest the car may be going for the two-mile line, m/s. Dial `exitEarlyMps`, 0 to 40. */
    fun exitEarlyMps(c: Calibration = CalibrationStore.latest): Double =
        c.dial("exitEarlyMps", NavEngine.EXIT_EARLY_MPS).coerceIn(0.0, 40.0)

    /** A step the voice never says (a straight-on rename) does not hold back the next step's
     *  lines ([NavEngine.update]). Dial `lookPastQuiet`, a switch, on by default. */
    fun lookPastQuiet(c: Calibration = CalibrationStore.latest): Boolean = c.dial("lookPastQuiet", 1.0) >= 0.5

    /** On a drive, a roundabout's or U-turn's far line that would come less than this many
     *  seconds before its near line is not said; the near line is the step's first
     *  ([NavEngine.farNearHold]). Dial `farNearGapS`: 0 turns the rule off, else 1 to 30. */
    fun farNearGapS(c: Calibration = CalibrationStore.latest): Double =
        c.dial("farNearGapS", NavEngine.FAR_NEAR_GAP_S).let { if (it <= 0.0) 0.0 else it.coerceIn(1.0, 30.0) }

    /** The farthest out a freeway exit's first approach line comes, in meters. Dial `exitFarM`: 0
     *  turns the rule off (the speed's far band, held), else 400 to [NavEngine.FAR_HOLD_MAX_M]. */
    fun exitFarM(c: Calibration = CalibrationStore.latest): Double =
        c.dial("exitFarM", NavEngine.EXIT_FAR_M).let { if (it <= 0.0) 0.0 else it.coerceIn(400.0, NavEngine.FAR_HOLD_MAX_M) }
}
