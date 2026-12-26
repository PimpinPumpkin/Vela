package app.vela.core.nav

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.location.StartFix

/**
 * A drive whose route was planned from a poor fix (SPEC 4.6, Rerouting): no usable fix, or one
 * wider than [POOR_ACC_M], such as a network fix in a parking garage GPS cannot reach. The route
 * starts where that fix put the car, which can be a street away from where it is. Until a fix of
 * [GOOD_ACC_M] or better says where the car is, the drive says nothing of that route (the card
 * still shows it). The first such fix decides: when it is no more than [OFF_M] plus its own
 * accuracy from the route's line, guidance starts with the opener; farther, the drive plans again
 * from that fix at once, quietly, as a start away from the route does. With no good fix in
 * [WAIT_FIXES], the route speaks as it would have. A route planned from a good fix is left to the
 * parking-lot rule ([StartJoin]).
 *
 * Each rule and number is a dial in the signed calibration (SPEC 11.5).
 */
object PoorStart {
    /** A route planned from a fix wider than this, or from none, was planned from a poor fix. */
    const val POOR_ACC_M = 100.0
    /** A fix this good or better says where the car is. */
    const val GOOD_ACC_M = 25.0
    /** A good fix farther than this plus its own accuracy from the route's line is not where the
     *  route starts. */
    const val OFF_M = 40.0
    /** Replans the drive asks before a failed one lets the old route speak. */
    const val ASKS = 3
    /** Fixes the drive waits for a good one before the old route speaks anyway: a GPS that stays
     *  wide never leaves the drive silent. */
    const val WAIT_FIXES = 30

    private fun Calibration.dial(key: String, def: Double): Double = tune(key, def).takeIf { it.isFinite() } ?: def

    /** The rule. Dial `poorStart`, a switch, on by default. */
    fun on(c: Calibration = CalibrationStore.latest): Boolean = c.dial("poorStart", 1.0) >= 0.5

    /** [POOR_ACC_M]. Dial `poorStartAccM`, 50 ([StartFix.MAX_ACC_M]) to 2000. */
    fun poorAccM(c: Calibration = CalibrationStore.latest): Double =
        c.dial("poorStartAccM", POOR_ACC_M).coerceIn(StartFix.MAX_ACC_M.toDouble(), 2000.0)

    /** [GOOD_ACC_M]. Dial `poorStartGoodM`, 5 to 50. */
    fun goodAccM(c: Calibration = CalibrationStore.latest): Double = c.dial("poorStartGoodM", GOOD_ACC_M).coerceIn(5.0, 50.0)

    /** [OFF_M]. Dial `poorStartOffM`, 10 to 300. */
    fun offM(c: Calibration = CalibrationStore.latest): Double = c.dial("poorStartOffM", OFF_M).coerceIn(10.0, 300.0)

    /** [ASKS]. Dial `poorStartAsks`, 1 to 10. */
    fun asks(c: Calibration = CalibrationStore.latest): Int = c.dial("poorStartAsks", ASKS.toDouble()).toInt().coerceIn(1, 10)

    /** [WAIT_FIXES]. Dial `poorStartWaitFixes`, 5 to 300. */
    fun waitFixes(c: Calibration = CalibrationStore.latest): Int = c.dial("poorStartWaitFixes", WAIT_FIXES.toDouble()).toInt().coerceIn(5, 300)

    /** Whether a route planned from a fix of [originAccM] meters was planned from a poor fix: null
     *  for a start at a chosen place, a simulated position or a fix of unknown accuracy (none of
     *  them poor), infinite for no usable fix. False with the rule off. */
    fun poor(originAccM: Double?, c: Calibration = CalibrationStore.latest): Boolean =
        on(c) && originAccM != null && !(originAccM <= poorAccM(c))

    /** What a fix says about a route planned from a poor fix: too wide to place the car, on the
     *  route's line, off it, or the last of [WAIT_FIXES] with no good fix. */
    enum class Verdict { WAIT, ON_LINE, OFF_LINE, NO_GOOD_FIX }

    /** What a fix of [accuracyM] (null: good) [fromLineM] from the route's line says, the
     *  [fixes]th since the drive started. */
    fun judge(fromLineM: Double, accuracyM: Double?, fixes: Int, c: Calibration = CalibrationStore.latest): Verdict = when {
        accuracyM != null && !(accuracyM <= goodAccM(c)) -> if (fixes >= waitFixes(c)) Verdict.NO_GOOD_FIX else Verdict.WAIT
        fromLineM - (accuracyM ?: 0.0) > offM(c) -> Verdict.OFF_LINE
        else -> Verdict.ON_LINE
    }

    /** [next], the engine's state after a fix the hold kept quiet, with no line marked said that
     *  [prev] had not said: the lines the hold drops are said once it ends. */
    fun unsaid(prev: NavState, next: NavState): NavState {
        val sameStep = next.stepIndex == prev.stepIndex
        return next.copy(
            spoken = if (sameStep) prev.spoken else emptySet(),
            chainedStep = prev.chainedStep, chainedBands = prev.chainedBands,
            aheadSpoken = if (sameStep && next.aheadStep == prev.aheadStep) prev.aheadSpoken else emptySet(),
            continuedStep = prev.continuedStep, startContinue = prev.startContinue,
            earlySaidStep = prev.earlySaidStep, stopCuedAtM = prev.stopCuedAtM,
        )
    }

    /** The fix a route was planned from, for a trip note: "a 1414 m fix", or "no fix". */
    fun originWords(originAccM: Double): String =
        if (originAccM.isFinite()) "a ${kotlin.math.round(originAccM).toInt()} m fix" else "no fix"
}
