package app.vela.core.nav

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore

/**
 * A drive that starts off its route's line, in a parking lot or up a driveway (SPEC 4.6,
 * Rerouting). The route begins on the road; the car has not reached it yet, so being off it is no
 * reason to reroute, and Google says nothing while a car finds its way out of a lot. Until the car
 * reaches the line ([NavState.joinPending]) the off-route hits stay at 0: no "Rerouting", no
 * reroute. The off-route rules come back once the car is on the line going its way, or when it
 * has gone another way: the grace ran out, it is far from where the route starts, or it is driving
 * away from the line at road speed.
 *
 * Each rule and number is a dial in the signed calibration (SPEC 11.5).
 */
object StartJoin {
    /** The first fix farther than this from the line starts the drive unjoined; within it, moving
     *  the line's way, the car has reached the route. */
    const val JOIN_M = 20.0
    /** How long the car has to reach the line, in fixes (one a second). */
    const val GRACE_S = 90
    /** A car this far from the route's first point, in a straight line, has gone another way. */
    const val AWAY_M = 300.0
    /** Road speed: a first fix this fast is on a road, not in a lot, and a car this fast that is
     *  [AWAY_GAIN_M] farther from the line than it has been has left the lot another way. */
    const val AWAY_MPS = 8.0
    /** How much farther from the line than its nearest, at road speed, is going another way. */
    const val AWAY_GAIN_M = 40.0

    private fun Calibration.dial(key: String, def: Double): Double = tune(key, def).takeIf { it.isFinite() } ?: def

    /** The rule. Dial `startJoin`, a switch, on by default. */
    fun on(c: Calibration = CalibrationStore.latest): Boolean = c.dial("startJoin", 1.0) >= 0.5

    /** A reroute asked before the car has been on its route, within [GRACE_S] of the start, plans
     *  again quietly, as a start away from the route does (`NavSession.reroute`). Dial
     *  `startQuiet`, a switch, on by default. */
    fun quietReplan(c: Calibration = CalibrationStore.latest): Boolean = c.dial("startQuiet", 1.0) >= 0.5

    /** [JOIN_M]. Dial `startJoinM`, 5 to 60. */
    fun joinM(c: Calibration = CalibrationStore.latest): Double = c.dial("startJoinM", JOIN_M).coerceIn(5.0, 60.0)

    /** [GRACE_S]. Dial `startJoinS`, 10 to 300. */
    fun graceFixes(c: Calibration = CalibrationStore.latest): Int = c.dial("startJoinS", GRACE_S.toDouble()).toInt().coerceIn(10, 300)

    /** [AWAY_M]. Dial `startJoinAwayM`, 100 to 1000. */
    fun awayM(c: Calibration = CalibrationStore.latest): Double = c.dial("startJoinAwayM", AWAY_M).coerceIn(100.0, 1000.0)

    /** [AWAY_MPS]. Dial `startJoinMps`, 3 to 30. */
    fun awayMps(c: Calibration = CalibrationStore.latest): Double = c.dial("startJoinMps", AWAY_MPS).coerceIn(3.0, 30.0)

    /** [AWAY_GAIN_M]. Dial `startJoinGainM`, 10 to 300. */
    fun gainM(c: Calibration = CalibrationStore.latest): Double = c.dial("startJoinGainM", AWAY_GAIN_M).coerceIn(10.0, 300.0)

    /**
     * Whether a drive that has not reached its line yet still has not, after this fix: the
     * [fixes] counted so far (0 on the first), [nearestM] the nearest it has been to the line
     * before this fix (negative on the first), [offM] from the line now, [withLine] when it moves
     * the line's way at a speed whose course counts (`NavEngine`'s heading term), at [speedMps],
     * [toStartM] in a straight line from the route's first point.
     */
    fun stillPending(
        fixes: Int, nearestM: Double, offM: Double, withLine: Boolean, speedMps: Double?, toStartM: Double,
        c: Calibration = CalibrationStore.latest,
    ): Boolean {
        if (!on(c)) return false
        val v = speedMps ?: 0.0
        return when {
            // Started on the line, or at road speed (on a road, not in a lot): on the route from
            // the first fix, whichever way the car points.
            fixes == 0 && (offM <= joinM(c) || v >= awayMps(c)) -> false
            // Reached the line, moving its way. A car waiting at the lot's exit, short of the
            // street, has not.
            offM <= joinM(c) && withLine -> false
            // Gone another way.
            fixes + 1 >= graceFixes(c) -> false
            toStartM > awayM(c) -> false
            v >= awayMps(c) && nearestM >= 0.0 && offM > nearestM + gainM(c) -> false
            else -> true
        }
    }
}
