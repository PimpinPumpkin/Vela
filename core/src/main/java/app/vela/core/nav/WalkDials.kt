package app.vela.core.nav

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.TravelMode

/**
 * The walking guidance rules' switches and thresholds (SPEC 4.3 Walking, SPEC 11.5). Each rule is
 * on by default and has a switch that turns it off, so a rule that misbehaves can be switched off
 * or retuned with a signed push. Every size is clamped where it is read.
 */
object WalkDials {
    /** Switch `walkOpenNamed`: the open foot router's walk is named from the map tiles. */
    fun openNamed(c: Calibration = CalibrationStore.latest): Boolean = c.tune("walkOpenNamed", 1.0) >= 0.5

    /** How long a walk waits for the tiles to name it, ms: dial `walkOpenNameMs` on a planning
     *  fetch, `walkOpenNameUrgentMs` on a reroute, each 300 to 8000. */
    fun openNameMs(urgent: Boolean, c: Calibration = CalibrationStore.latest): Long =
        (if (urgent) c.tune("walkOpenNameUrgentMs", OPEN_NAME_URGENT_MS) else c.tune("walkOpenNameMs", OPEN_NAME_MS))
            .takeIf { it.isFinite() }?.coerceIn(300.0, 8_000.0)?.toLong() ?: (if (urgent) OPEN_NAME_URGENT_MS else OPEN_NAME_MS).toLong()

    /** Switch `walkJogs`: two turns close together on a walk are one movement ([walkJogM]). */
    fun jogs(c: Calibration = CalibrationStore.latest): Boolean = c.tune("walkJogs", 1.0) >= 0.5

    /** A walk's turn followed by another within this many meters is one movement: a crossing
     *  between two sidewalks. Dial `walkJogM`, 5 to 40. */
    fun jogM(c: Calibration = CalibrationStore.latest): Double =
        c.tune("walkJogM", JOG_M).takeIf { it.isFinite() }?.coerceIn(5.0, 40.0) ?: JOG_M

    /** Whether a trip in [mode] looks up and says traffic lights and stop signs. Switch
     *  `walkLightCues`: on, a walk gets none; off, a walk gets them as a drive or a ride does. */
    fun lightCues(mode: TravelMode, c: Calibration = CalibrationStore.latest): Boolean =
        mode != TravelMode.WALK || c.tune("walkLightCues", 1.0) < 0.5

    /** Switch `walkStartPass`: the turns a walk's first fix is already past are passed silently. */
    fun startPass(c: Calibration = CalibrationStore.latest): Boolean = c.tune("walkStartPass", 1.0) >= 0.5

    /** How far along the route the first fix is looked for, meters. Dial `walkStartPassM`, 20 to 300. */
    fun startPassM(c: Calibration = CalibrationStore.latest): Double =
        c.tune("walkStartPassM", START_PASS_M).takeIf { it.isFinite() }?.coerceIn(20.0, 300.0) ?: START_PASS_M

    /** A turn counts as passed only this far behind the first fix, meters: a walker standing at a
     *  corner is told to turn there. Dial `walkStartPassMinM`, 0 to 30. */
    fun startPassMinM(c: Calibration = CalibrationStore.latest): Double =
        c.tune("walkStartPassMinM", START_PASS_MIN_M).takeIf { it.isFinite() }?.coerceIn(0.0, 30.0) ?: START_PASS_MIN_M

    /** Switch `walkDistanceOnly`: a walk leaves its route by distance only; the course never
     *  counts against it ([NavEngine.update]'s `headingRule`). A walker turns round in a step, and
     *  the foot router asked again from the walker answers the same way, so walking against the
     *  line rerouted every few seconds to the same line. */
    fun distanceOnly(c: Calibration = CalibrationStore.latest): Boolean = c.tune("walkDistanceOnly", 1.0) >= 0.5

    /** Switch `walkShortBands`: a walk's approach lines and "then" take a GPX ride's distances
     *  ([NavEngine.TRACK_FAR_MIN_M], [NavEngine.TRACK_NEAR_MIN_M], [NavEngine.TRACK_CHAIN_M]) and a
     *  turn further on is never said early as "then" for being due at once. */
    fun shortBands(c: Calibration = CalibrationStore.latest): Boolean = c.tune("walkShortBands", 1.0) >= 0.5

    const val OPEN_NAME_MS = 3_000.0
    const val OPEN_NAME_URGENT_MS = 1_500.0
    /** Wider than a GPX ride's 15 m: a crossing of a four-lane street between its sidewalks. */
    const val JOG_M = 25.0
    const val START_PASS_M = 100.0
    const val START_PASS_MIN_M = 5.0
}
