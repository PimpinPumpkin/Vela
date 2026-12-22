package app.vela.core.nav

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore

/**
 * How often a drive asks Google again (SPEC 4.6, Rechecks and faster routes), as the fleet runs
 * it: the compiled defaults in [NavSession], each overridable from the signed calibration's
 * `tuning` map (SPEC 11), so the cadence can change without a release. Every value is clamped:
 * a bad push can neither stop the re-checks nor flood Google.
 */
object RecheckDials {
    private fun Calibration.dial(key: String, def: Double): Double = tune(key, def).takeIf { it.isFinite() } ?: def

    /** The normal re-check interval, before its +/-25% spread. Dial `recheckSec`, 60 to 600. */
    fun recheckMs(c: Calibration = CalibrationStore.latest): Long = (c.dial("recheckSec", NavSession.RECHECK_INTERVAL_MS / 1000.0).coerceIn(60.0, 600.0) * 1000).toLong()

    /** The interval while the drive keeps other routes on the map, never over [recheckMs]. Dial
     *  `altRecheckSec`, 60 to 600: 600 leaves the normal cadence. */
    fun altRecheckMs(c: Calibration = CalibrationStore.latest): Long = minOf((c.dial("altRecheckSec", NavSession.ALT_RECHECK_INTERVAL_MS / 1000.0).coerceIn(60.0, 600.0) * 1000).toLong(), recheckMs(c))

    /** A re-check right after a turn, for the other routes. Dial `altTurnRecheck`, a switch, on. */
    fun altTurnRecheck(c: Calibration = CalibrationStore.latest): Boolean = c.dial("altTurnRecheck", 1.0) >= 0.5

    /** The interval while the car crawls. Dial `crawlRecheckSec`, 20 to 120, never over [recheckMs]. */
    fun crawlRecheckMs(c: Calibration = CalibrationStore.latest): Long = minOf((c.dial("crawlRecheckSec", NavSession.CRAWL_RECHECK_INTERVAL_MS / 1000.0).coerceIn(20.0, 120.0) * 1000).toLong(), recheckMs(c))

    /** Early asks per crawl. Dial `crawlTries`, 0 (crawl watch off) to 10. */
    fun crawlTries(c: Calibration = CalibrationStore.latest): Int = c.dial("crawlTries", NavSession.CRAWL_FAST_TRIES.toDouble()).toInt().coerceIn(0, 10)

    /** A crawl this long over starts the count again. Dial `crawlResetSec`, 30 to 600. */
    fun crawlResetMs(c: Calibration = CalibrationStore.latest): Long = (c.dial("crawlResetSec", NavSession.CRAWL_RESET_MS / 1000.0).coerceIn(30.0, 600.0) * 1000).toLong()

    /** The interval while the route is degraded or off Google's line (the fast heal). Dial
     *  `degradedRecheckSec`, 10 to 120, never over [recheckMs]. */
    fun degradedRecheckMs(c: Calibration = CalibrationStore.latest): Long = minOf((c.dial("degradedRecheckSec", NavSession.DEGRADED_RECHECK_INTERVAL_MS / 1000.0).coerceIn(10.0, 120.0) * 1000).toLong(), recheckMs(c))

    /** Fast-heal asks per degraded route. Dial `degradedTries`, 0 (fast heal off) to 10. */
    fun degradedTries(c: Calibration = CalibrationStore.latest): Int = c.dial("degradedTries", NavSession.DEGRADED_FAST_TRIES.toDouble()).toInt().coerceIn(0, 10)

    /** A route off Google's line still re-checks this near the end, while its fast heal lasts.
     *  Dial `offLineRecheckM`, 100 to [NavSession.MIN_RECHECK_DISTANCE_M]. */
    fun offLineMinRecheckM(c: Calibration = CalibrationStore.latest): Double = c.dial("offLineRecheckM", NavSession.OFF_LINE_MIN_RECHECK_M).coerceIn(100.0, NavSession.MIN_RECHECK_DISTANCE_M)

    /** How far ahead of the car a recheck's traffic follows [TrafficHold]'s rules; past it the
     *  spans are replaced whole. Dial `trafficHoldM`, 0 (the hold off) to 5,000. */
    fun trafficHoldM(c: Calibration = CalibrationStore.latest): Double = c.dial("trafficHoldM", TrafficHold.NEAR_M).coerceIn(0.0, 5_000.0)

    /** Under this share of the step's own pace is a crawl. Dial `crawlFraction`, 0.1 to 0.8. */
    fun crawlFraction(c: Calibration = CalibrationStore.latest): Double = c.dial("crawlFraction", NavSession.CRAWL_FRACTION).coerceIn(0.1, 0.8)

    /** A step timed slower than this never counts. Dial `crawlMinPaceMps`, 5 to 30. */
    fun crawlMinPaceMps(c: Calibration = CalibrationStore.latest): Double = c.dial("crawlMinPaceMps", NavSession.CRAWL_MIN_PACE_MPS).coerceIn(5.0, 30.0)
}
