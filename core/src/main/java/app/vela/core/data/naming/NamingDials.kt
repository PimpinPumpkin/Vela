package app.vela.core.data.naming

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore

/**
 * The rules that name a drive's steps on Google's line that can be switched off or retuned from
 * the signed calibration's `tuning` map (SPEC 11.5) without a release. Each number is clamped
 * where it is read.
 */
object NamingDials {
    private fun Calibration.dial(key: String, def: Double): Double = tune(key, def).takeIf { it.isFinite() } ?: def

    /** A stretch's match whose road pieces did not come keeps its own steps, and the tiles only
     *  name its bare turns ([StretchNamer]). Switch `matchKeepsSteps`, on by default; off, the
     *  tiles' steps replace the match when they have names. */
    fun matchKeepsSteps(c: Calibration = CalibrationStore.latest): Boolean = c.dial("matchKeepsSteps", 1.0) >= 0.5

    /** How near a bare turn of such a match the tiles' step of the same type must be to name it,
     *  in meters. Dial `matchTileNameM`, 10 to 100. */
    fun matchTileNameM(c: Calibration = CalibrationStore.latest): Double =
        c.dial("matchTileNameM", StretchNamer.TILE_NAME_M).coerceIn(10.0, 100.0)

    /** One of Google's keeps or slight turns off onto another road counts as a step the route
     *  must have even where the line does not bend ([HybridRoute.googleStepsWithout]): one the open
     *  route has no step for gets a stretch, and one the built route still lacks is counted.
     *  Switch `googleKeepSteps`, on by default. */
    fun googleKeepSteps(c: Calibration = CalibrationStore.latest): Boolean = c.dial("googleKeepSteps", 1.0) >= 0.5

    /** Such a keep that the built route still has no step for becomes a keep step at Google's
     *  point ([GoogleKeepFill]). Switch `googleKeepFill`, on by default; off, the route goes out as
     *  it was built. */
    fun googleKeepFill(c: Calibration = CalibrationStore.latest): Boolean = c.dial("googleKeepFill", 1.0) >= 0.5

    /** Where a stretch gives way to the open route, a step with no road of its own is on the open
     *  route's road from there ([HybridRoute.stitch]). Switch `seamRoad`, on by default. */
    fun seamRoad(c: Calibration = CalibrationStore.latest): Boolean = c.dial("seamRoad", 1.0) >= 0.5

    /** How far past Google's point a name change, or a straight-on step, belongs to the keep, in
     *  meters. Dial `googleKeepFillAheadM`, 0 to 400. */
    fun googleKeepFillAheadM(c: Calibration = CalibrationStore.latest): Double =
        c.dial("googleKeepFillAheadM", GoogleKeepFill.AHEAD_M).coerceIn(0.0, 400.0)

    /** How far from Google's point along the line the open router's junction may be for its lanes
     *  to be the keep's, in meters. Dial `googleKeepFillLaneM`, 30 to 400. */
    fun googleKeepFillLaneM(c: Calibration = CalibrationStore.latest): Double =
        c.dial("googleKeepFillLaneM", GoogleKeepFill.LANE_M).coerceIn(30.0, 400.0)

    /** The tiles say Google's keep or slight turn between two highways where they draw no link
     *  road and the line bends too little for a turn ([LineNamer]). Switch `tileGoogleKeeps`, on
     *  by default. */
    fun tileGoogleKeeps(c: Calibration = CalibrationStore.latest): Boolean = c.dial("tileGoogleKeeps", 1.0) >= 0.5

    /** How far from every other step of the tiles such a keep must be, in meters. Dial
     *  `tileGoogleKeepClearM`, 30 to 400. */
    fun tileGoogleKeepClearM(c: Calibration = CalibrationStore.latest): Double =
        c.dial("tileGoogleKeepClearM", LineNamer.GOOGLE_KEEP_CLEAR_M).coerceIn(30.0, 400.0)

    /** A step onto a street named in a script other than Latin takes the Latin name of Google's
     *  step at the same corner, and the departure's street the name of the street Google gives the
     *  same stretch of line, for a reader who cannot read that script ([GoogleLatinNames]).
     *  Switch `googleLatinNames`, on by default. */
    fun googleLatinNames(c: Calibration = CalibrationStore.latest): Boolean = c.dial("googleLatinNames", 1.0) >= 0.5

    /** How far before the step along the line Google's step may sit, in meters. Dial
     *  `googleLatinBeforeM`, 20 to 300. */
    fun googleLatinBeforeM(c: Calibration = CalibrationStore.latest): Double =
        c.dial("googleLatinBeforeM", GoogleLatinNames.BEFORE_M).coerceIn(20.0, 300.0)

    /** How far after the step Google's step may sit, in meters. Dial `googleLatinAfterM`, 0 to 150. */
    fun googleLatinAfterM(c: Calibration = CalibrationStore.latest): Double =
        c.dial("googleLatinAfterM", GoogleLatinNames.AFTER_M).coerceIn(0.0, 150.0)

    /** How many meters of line the departure's street must share with a street Google names
     *  before it takes that name. Dial `googleLatinDepartM`, 30 to 1000. */
    fun googleLatinDepartM(c: Calibration = CalibrationStore.latest): Double =
        c.dial("googleLatinDepartM", GoogleLatinNames.DEPART_M).coerceIn(30.0, 1000.0)
}
