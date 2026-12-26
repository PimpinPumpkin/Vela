package app.vela.core.nav

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore

/**
 * A drive that starts off its route's line, in a parking lot or up a driveway (SPEC 4.6,
 * Rerouting). The route begins on the road; the car has not reached it yet, so being off it is no
 * reason to reroute, and Google says nothing while a car finds its way out of a lot. Until the car
 * reaches the line ([NavState.joinPending]) the off-route hits stay at 0: no "Rerouting", no
 * reroute. The off-route rules come back once the car is on the line going its way, or on the
 * street at the heading term's speed whichever way it points, or when it has gone another way:
 * the grace ran out, it is far from where it started, or it is driving away from the line.
 *
 * Each rule and number is a dial in the signed calibration (SPEC 11.5).
 */
object StartJoin {
    /** The first fix farther than this from the line starts the drive unjoined; within it, moving
     *  the line's way, the car has reached the route. */
    const val JOIN_M = 20.0
    /** How long the car has to reach the line, in fixes (one a second). */
    const val GRACE_S = 90
    /** A car this much farther from the route's first point than where it started, in a straight
     *  line, has gone another way. */
    const val AWAY_M = 300.0
    /** Road speed: a first fix this fast is on a road, not in a lot, and a car this fast that is
     *  [AWAY_GAIN_M] farther from the line than it has been has left the lot another way. */
    const val AWAY_MPS = 8.0
    /** How much farther from the line than its nearest, at road speed, is going another way. */
    const val AWAY_GAIN_M = 40.0
    /** How much farther from the line than its nearest is going another way at any speed. */
    const val FAR_GAIN_M = 90.0
    /** A first fix whose accuracy is worse than this does not say whether the car starts on the
     *  line: the first one at least this good does. */
    const val FIRST_ACC_M = 20.0
    /** Fixes in a row on the line at the heading term's speed, whichever way the car points, that
     *  put it on the street. */
    const val ON_STREET_FIXES = 2
    /** Fixes in a row inside the drive's off-route corridor going against the line, at the heading
     *  term's speed, that are a wrong way beside the route's street, not a lot ([WRONG_WAY_DEG]). */
    const val WRONG_WAY_FIXES = 2
    /** "Against the line": the car's course this far off the line's way, or more. Turned round, not
     *  across: a lot's exit lane meets the street square on, at 90 degrees. */
    const val WRONG_WAY_DEG = 120.0

    /** The farthest from the line the wrong-way count reaches, however wide a poor fix makes the
     *  off-route corridor: past it a frontage aisle of a lot, not the road beside the street. */
    const val WRONG_WAY_MAX_M = 40.0
    /** The first good fix says whether the drive starts on its line only within this many fixes of
     *  the start ([FIRST_ACC_M]): a fix that comes later is not where the car started. */
    const val FIRST_FIXES = 5
    /** A car this far in a straight line from where it started has set off: a re-check's route from
     *  where it is may take the place of the one it has not reached ([recheckRoute])... */
    const val LOT_MOVED_M = 40.0
    /** ...when that route is on the same roads from this far on to the end. */
    const val LOT_JOIN_M = 500.0
    /** A quiet replan is still asked this many fixes past the grace ([quietReplan]). */
    const val QUIET_SLACK_FIXES = 10

    private fun Calibration.dial(key: String, def: Double): Double = tune(key, def).takeIf { it.isFinite() } ?: def

    /** The rule. Dial `startJoin`, a switch, on by default. */
    fun on(c: Calibration = CalibrationStore.latest): Boolean = c.dial("startJoin", 1.0) >= 0.5

    /** A reroute asked before the car has been on its route, within [GRACE_S] plus
     *  [QUIET_SLACK_FIXES] fixes of the start, plans again quietly, as a start away from the route
     *  does (`NavSession.reroute`). Dial `startQuiet`, a switch, on by default. */
    fun quietReplan(c: Calibration = CalibrationStore.latest): Boolean = c.dial("startQuiet", 1.0) >= 0.5

    /** A re-check while the car has not reached its route yet may bring the route from where the
     *  car is (`NavSession.lotRoute`). Dial `startRecheck`, a switch, on by default. */
    fun recheckRoute(c: Calibration = CalibrationStore.latest): Boolean = c.dial("startRecheck", 1.0) >= 0.5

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

    /** [FAR_GAIN_M]. Dial `startJoinFarGainM`, [gainM] to 500. */
    fun farGainM(c: Calibration = CalibrationStore.latest): Double = c.dial("startJoinFarGainM", FAR_GAIN_M).coerceIn(gainM(c), 500.0)

    /** [WRONG_WAY_FIXES]. Dial `startJoinWrongFixes`, 1 to 10. */
    fun wrongFixes(c: Calibration = CalibrationStore.latest): Int = c.dial("startJoinWrongFixes", WRONG_WAY_FIXES.toDouble()).toInt().coerceIn(1, 10)

    /** [WRONG_WAY_DEG]. Dial `startJoinWrongDeg`, 90 to 170. */
    fun wrongDeg(c: Calibration = CalibrationStore.latest): Double = c.dial("startJoinWrongDeg", WRONG_WAY_DEG).coerceIn(90.0, 170.0)

    /** [FIRST_FIXES]. Dial `startJoinFirstFixes`, 1 to 30. */
    fun firstFixes(c: Calibration = CalibrationStore.latest): Int = c.dial("startJoinFirstFixes", FIRST_FIXES.toDouble()).toInt().coerceIn(1, 30)

    /** [FIRST_ACC_M]. Dial `startJoinAccM`, 5 to 50. */
    fun firstAccM(c: Calibration = CalibrationStore.latest): Double = c.dial("startJoinAccM", FIRST_ACC_M).coerceIn(5.0, 50.0)

    /**
     * [state] after a fix, for a drive that has not reached its line yet ([NavState.joinPending]):
     * [offM] from the line now, [accuracyM] the fix's own (null: good), [withLine] when it moves
     * the line's way at a speed whose course counts (`NavEngine`'s heading term), [offLineDeg] how
     * far its course is off the line's way at that speed (null below it or with no course), at
     * [speedMps], [toStartM] in a straight line from the route's first point, inside the drive's
     * off-route corridor when within [corridorM] of the line. Only the join fields change.
     */
    fun next(
        state: NavState, offM: Double, accuracyM: Double?, withLine: Boolean, speedMps: Double?, toStartM: Double,
        offLineDeg: Double? = null, corridorM: Double = 0.0,
        c: Calibration = CalibrationStore.latest,
    ): NavState {
        val v = speedMps ?: 0.0
        val good = accuracyM == null || accuracyM <= firstAccM(c)
        val first = !state.joinJudged && good && state.joinFixes < firstFixes(c)
        val join = joinM(c)
        val onStreet = if (offM <= join && v >= NavEngine.HEADING_MIN_MPS) state.joinOnStreet + 1 else 0
        // Beside the street, inside the corridor, going the other way along it: a car driving the
        // wrong way down the route's street, or a road beside it, not one in a lot.
        val wrong = if (offM <= minOf(corridorM, WRONG_WAY_MAX_M) && offLineDeg != null && offLineDeg >= wrongDeg(c)) state.joinWrong + 1 else 0
        val startM = if (state.joinStartM < 0.0) toStartM else state.joinStartM
        val nearest = state.joinOffM
        val pending = on(c) && when {
            // Started on the line, or at road speed (on a road, not in a lot): on the route from
            // the first good fix, whichever way the car points.
            first && (offM <= join || v >= awayMps(c)) -> false
            // Reached the line moving its way. A car waiting at the lot's exit, short of the
            // street, has not.
            offM <= join && withLine -> false
            // On the street at speed whichever way it points: going the wrong way along the route's
            // own street is a wrong way, not a lot.
            onStreet >= ON_STREET_FIXES -> false
            wrong >= wrongFixes(c) -> false
            // Gone another way.
            state.joinFixes + 1 >= graceFixes(c) -> false
            toStartM - startM > awayM(c) -> false
            nearest >= 0.0 && offM > nearest + gainM(c) && (v >= awayMps(c) || offM > nearest + farGainM(c)) -> false
            else -> true
        }
        return state.copy(
            joinPending = pending,
            joinFixes = state.joinFixes + 1,
            joinOffM = if (nearest < 0.0) offM else minOf(nearest, offM),
            joinStartM = startM,
            joinJudged = state.joinJudged || good,
            joinOnStreet = onStreet,
            joinWrong = wrong,
        )
    }
}
