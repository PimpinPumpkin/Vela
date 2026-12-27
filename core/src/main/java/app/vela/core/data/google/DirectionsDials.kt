package app.vela.core.data.google

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore

/**
 * How many times one route fetch asks Google for directions, and how long it waits between tries
 * (SPEC 4.1), as the fleet runs it: compiled defaults, each overridable from the signed
 * calibration's `tuning` map (SPEC 11) and clamped, so a bad push can neither stop the asks nor
 * flood Google. A dial that is not a finite number is the default.
 */
object DirectionsDials {
    /** Tries on a planning fetch. */
    const val PLAN_TRIES = 3
    /** Tries on a reroute under a deadline. */
    const val REROUTE_TRIES = 1
    /** The wait before retry n is this times n, jittered by half. */
    const val RETRY_MS = 300L

    private fun Calibration.dial(key: String, def: Double): Double = tune(key, def).takeIf { it.isFinite() } ?: def

    /** Dials `directionsTries` (planning) and `directionsRerouteTries` (urgent), each 1 to 3. */
    fun tries(urgent: Boolean, c: Calibration = CalibrationStore.latest): Int =
        if (urgent) c.dial("directionsRerouteTries", REROUTE_TRIES.toDouble()).toInt().coerceIn(1, 3)
        else c.dial("directionsTries", PLAN_TRIES.toDouble()).toInt().coerceIn(1, 3)

    /** Dial `directionsRetryMs`, 200 to 5000. */
    fun retryMs(c: Calibration = CalibrationStore.latest): Long = c.dial("directionsRetryMs", RETRY_MS.toDouble()).coerceIn(200.0, 5000.0).toLong()

    /** How far a point of the open route may run from Google's line before the two routes go
     *  different ways ([divergeBackM]), and how often the open route is read for it. */
    const val DIVERGE_BACK_M = 500.0
    const val DIVERGE_BACK_STEP_M = 100.0

    /** Switch `stopsGoogleLine`, on: a drive with stops follows Google's line leg by leg when
     *  Google's route passes every stop (StopLegs); off, it is the open router's route through the
     *  stops with Google's traffic, snapped along Google's line only where the two part. */
    fun stopsGoogleLine(c: Calibration = CalibrationStore.latest): Boolean = c.dial("stopsGoogleLine", 1.0) >= 0.5

    /** Switch `stopsTurnRound`, on: a reroute through stops sets Google's route through them
     *  aside for the open router's when Google's turns the car round and the open router's turns
     *  it round less for little more time, as a reroute without stops does; off, Google's route
     *  through the stops is taken whichever way it starts. */
    fun stopsTurnRound(c: Calibration = CalibrationStore.latest): Boolean = c.dial("stopsTurnRound", 1.0) >= 0.5

    /** Switch `lineNamedFallback`, on: with the open router silent, Google's top route has its
     *  turns named from the map tiles (`GOOGLE_LINE_NAMED`, marked short of names); off, it goes
     *  out with Google's abbreviated steps. */
    fun lineNamedFallback(c: Calibration = CalibrationStore.latest): Boolean = c.dial("lineNamedFallback", 1.0) >= 0.5

    /** Switch `earlyRoute`, on: a planning fetch hands the screen the first whole answer (Google's
     *  routes, or the open router's with Google off) while the turns are still being put together
     *  ([app.vela.core.model.Route.early]); off, nothing is drawn until they are. */
    fun earlyRoute(c: Calibration = CalibrationStore.latest): Boolean = c.dial("earlyRoute", 1.0) >= 0.5

    /** Switch `pickedOnLine`, on: one of Google's other routes, picked from the list or leading a
     *  drive's answer, is built on its own line the way the top route is (`nameRoute`); off, the
     *  open router is snapped through 12 points of it first. */
    fun pickedOnLine(c: Calibration = CalibrationStore.latest): Boolean = c.dial("pickedOnLine", 1.0) >= 0.5

    /** Switch `divergeBack`, on: the open route also leaves Google's course where a point of its
     *  own line is [divergeBackM] from Google's ([app.vela.core.data.RouteGeometry.strays]), so an
     *  out-and-back Google does not make counts; off, only Google's line is read against the open
     *  route's. */
    fun divergeBack(c: Calibration = CalibrationStore.latest): Boolean = c.dial("divergeBack", 1.0) >= 0.5

    /** Dial `divergeBackM`, 100 to 5000. */
    fun divergeBackM(c: Calibration = CalibrationStore.latest): Double = c.dial("divergeBackM", DIVERGE_BACK_M).coerceIn(100.0, 5000.0)

    /** Dial `divergeBackStepM`, 25 to 1000: the open route is read every this many meters. */
    fun divergeBackStepM(c: Calibration = CalibrationStore.latest): Double = c.dial("divergeBackStepM", DIVERGE_BACK_STEP_M).coerceIn(25.0, 1000.0)

    /** Switch `googleStepPoints`, on: Google's own short step list is placed step by step at each
     *  step's point on the line, between a start and an arrival
     *  ([app.vela.core.data.google.parse.DirectionsParser.placeAtPoints]); off, by each step's share
     *  of the step meters, with the last step at the line's end. */
    fun googleStepPoints(c: Calibration = CalibrationStore.latest): Boolean = c.dial("googleStepPoints", 1.0) >= 0.5

    /** Switch `googleRingNotExit`, on: a step of Google's that takes a numbered exit of a junction
     *  ("At Gatwick Interchange, take the 2nd exit onto M23", a roundabout named for its place) or
     *  leaves a parking lot ("Exit the parking lot toward West St") is no exit off a road
     *  ([app.vela.core.data.google.parse.DirectionsParser.exitSigns]); off, only a step whose words
     *  say "roundabout" is left out. */
    fun googleRingNotExit(c: Calibration = CalibrationStore.latest): Boolean = c.dial("googleRingNotExit", 1.0) >= 0.5

    /** What [retried] got: the answer (empty when no try answered), the tries spent, and whether
     *  Google refused. */
    data class Asked<T>(val answer: List<T>, val tries: Int, val refused: Boolean)

    /**
     * Asks [once] up to [tries] times until it answers something, pausing [retryMs] times the
     * attempt number before each retry. An empty answer or a failure is retried: the keyless
     * endpoint hands back an empty reply now and then, worst right after a burst of requests. A
     * [GoogleRefusedException] ends it at once.
     */
    suspend fun <T> retried(
        tries: Int,
        retryMs: Long,
        pause: suspend (Long) -> Unit = { kotlinx.coroutines.delay(app.vela.core.util.Jitter.around(it, 0.5)) },
        once: suspend () -> List<T>,
    ): Asked<T> {
        var answer: List<T> = emptyList()
        for (attempt in 0 until tries) {
            if (attempt > 0) pause(retryMs * attempt)
            val r = runCatching { once() }
            answer = r.getOrNull().orEmpty()
            if (answer.isNotEmpty()) return Asked(answer, attempt + 1, refused = false)
            if (r.exceptionOrNull() is GoogleRefusedException) return Asked(answer, attempt + 1, refused = true)
        }
        return Asked(answer, tries, refused = false)
    }
}
