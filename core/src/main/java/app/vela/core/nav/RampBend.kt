package app.vela.core.nav

import app.vela.core.model.LatLng
import kotlin.math.abs

/** How far the route's line turns across a ramp or fork, which picks the turn card's arrow as Google's card does: a Y where the
 *  road runs on (a numbered exit leaving at a gentle gore measures about 4 degrees), a bent arrow beside the other road where it
 *  turns off (about 11). */
object RampBend {
    /** Between the two cases. */
    const val FORK_MAX_DEG = 7.0

    private const val BACK_M = 30.0
    private const val LOOK_M = 90.0

    fun isFork(bendDeg: Double?): Boolean = bendDeg != null && abs(bendDeg) < FORK_MAX_DEG

    /** The turn from the heading [BACK_M] before [location] on [polyline] to the heading [LOOK_M] past it, positive to the right;
     *  null when the point is not on the line. [cum] is the line's [RouteProjection.cumulative]. */
    fun bendAt(polyline: List<LatLng>, cum: DoubleArray, location: LatLng): Double? {
        val a = RouteProjection.alongMeters(polyline, cum, location, 30.0) ?: return null
        val before = RouteProjection.bearingAt(polyline, cum, (a - BACK_M).coerceAtLeast(0.0))
        val after = RouteProjection.bearingAt(polyline, cum, (a + LOOK_M).coerceAtMost(cum.last()))
        return app.vela.core.data.RouteGeometry.bearingDelta(before, after)
    }
}
