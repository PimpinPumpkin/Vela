package app.vela.core.nav

import app.vela.core.data.RouteGeometry
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos

/**
 * Which road a moving car's reroute starts on, where two roads lie on top of each other on the map (SPEC 4.6): a freeway over
 * a street, a ramp over a cross street. The position is a few meters from both. Google is asked without a heading and takes
 * the nearest; the open router is told the heading. A route that starts on the street below has a car up on the freeway off
 * it seconds later, and the next reroute starts there again.
 *
 * Google's route is set aside only when the car's speed settles it, so one that merely turns off soon is never touched.
 */
object StartRoad {
    /** The starts are compared over this much: a street under a freeway can run beside it for a few hundred meters. */
    const val HEAD_M = 250.0

    /** Two drawings of one road lie within this. */
    const val SAME_ROAD_M = 15.0

    /** A start more than this off the car's course is on another road. */
    const val HEADING_TOL_DEG = 60.0

    /** Slower than this a car can still turn into any street (43 km/h). */
    const val MIN_SPEED_MPS = 12.0

    /** A first step shorter than this says little about its road's speed. */
    private const val MIN_STEP_M = 100.0
    private const val CHORD_FROM_M = 5.0
    private const val CHORD_TO_M = 60.0
    private const val STEP_M = 20.0

    /**
     * True when [google] starts on a road the car is not on: it parts from [open], which was asked with [headingDeg] and
     * starts along it, and either sets off across the car's course or along a road far too slow for the car's [speedMps].
     */
    fun offTheRoad(google: Route, open: Route?, headingDeg: Double?, speedMps: Double?): Boolean {
        if (open == null || headingDeg == null || speedMps == null || speedMps < MIN_SPEED_MPS) return false
        if (google.polyline.size < 2 || open.polyline.size < 2 || sharesStart(google.polyline, open.polyline)) return false
        if (!leavesAlong(open.polyline, headingDeg) || tooFastFor(speedMps, firstRoadSpeed(open))) return false
        return !leavesAlong(google.polyline, headingDeg) || tooFastFor(speedMps, firstRoadSpeed(google))
    }

    /** The speed the router gives the road [r] starts on, null when it does not say. */
    internal fun firstRoadSpeed(r: Route): Double? =
        r.maneuvers.firstOrNull()?.takeIf { it.durationSeconds > 0.0 && it.distanceMeters >= MIN_STEP_M }?.let { it.distanceMeters / it.durationSeconds }

    /** A car at [speedMps] is not on a road driven at [roadMps]. */
    internal fun tooFastFor(speedMps: Double, roadMps: Double?): Boolean = roadMps != null && speedMps > roadMps * 1.5 + 4.0

    /** Whether [line] leaves along [headingDeg], or is too short to tell. */
    internal fun leavesAlong(line: List<LatLng>, headingDeg: Double): Boolean {
        val cum = RouteProjection.cumulative(line)
        val total = cum.last()
        if (total < 10.0) return true
        val a = RouteProjection.pointAt(line, cum, minOf(CHORD_FROM_M, total * 0.1))
        val b = RouteProjection.pointAt(line, cum, minOf(CHORD_TO_M, total))
        if (a.distanceTo(b) < 5.0) return true
        val course = Math.toDegrees(atan2((b.lng - a.lng) * cos(Math.toRadians(a.lat)), b.lat - a.lat))
        return abs((course - headingDeg + 900.0) % 360.0 - 180.0) <= HEADING_TOL_DEG
    }

    /** Whether the first [HEAD_M] of [a] run along [b], as far as both go. */
    internal fun sharesStart(a: List<LatLng>, b: List<LatLng>): Boolean {
        val aCum = RouteProjection.cumulative(a)
        val bCum = RouteProjection.cumulative(b)
        val end = bCum.indexOfFirst { it >= HEAD_M + 4 * STEP_M }.let { if (it < 0) b.lastIndex else it }
        val head = b.subList(0, end + 1)
        val grid = RouteGeometry.SegmentGrid(head, bCum.copyOf(end + 1))
        val upTo = minOf(HEAD_M, aCum.last(), bCum[end])
        var m = 0.0
        while (m <= upTo) {
            if (grid.along(RouteProjection.pointAt(a, aCum, m), SAME_ROAD_M) == null) return false
            m += STEP_M
        }
        return true
    }
}
