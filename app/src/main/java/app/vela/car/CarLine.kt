package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TrafficSpan
import app.vela.core.nav.RouteProjection
import app.vela.core.nav.RouteSmoothing

/**
 * A route's line as the car draws it, the phone's drawn line: [Route.drawPolyline] (the open map's
 * roads where the hybrid route has them, Google's line nudged onto the roads' middle by
 * `RoadCenter` elsewhere) else the router's line, through the phone's smoothing
 * (`RouteSmoothing`). Guidance runs on [Route.polyline]; a distance along it maps onto this line
 * by the ratio of the two lengths ([scale]), as the phone maps its traffic spans and its turn
 * arrows ([app.vela.core.nav.TurnArrowGeometry]).
 */
internal class CarLine private constructor(val route: Route, val poly: List<LatLng>, val cum: DoubleArray, val scale: Double) {
    val total: Double get() = cum.last()

    /** The route's traffic spans in meters along this line. */
    val spans: List<TrafficSpan> by lazy {
        if (scale == 1.0) route.trafficSpans
        else route.trafficSpans.map { TrafficSpan(it.level, it.startMeters * scale, it.lengthMeters * scale) }
    }

    /** This line for [other], a copy of its route with new traffic or lights: the geometry is kept,
     *  only the spans follow [other]. */
    fun withRoute(other: Route): CarLine = CarLine(other, poly, cum, scale)

    companion object {
        /** Whether [a] and [b] draw the same line and shields: a re-check that swaps in a copy with
         *  new traffic or lights keeps the lists, so this is identity, not a comparison. */
        fun sameGeometry(a: Route?, b: Route): Boolean =
            a != null && a.polyline === b.polyline && a.drawPolyline === b.drawPolyline && a.legs === b.legs

        /** The line [route] is drawn along: the phone's drawn line, smoothed as the phone smooths it. */
        fun drawn(route: Route): List<LatLng> {
            val raw = route.drawPolyline?.takeIf { it.size >= 2 } ?: route.polyline
            if (raw.size < 2) return raw
            return runCatching {
                RouteSmoothing.roundBends(RouteSmoothing.removeZigzags(RouteSmoothing.straightenCircles(raw)))
            }.getOrNull()?.takeIf { it.size >= 2 } ?: raw
        }

        fun of(route: Route): CarLine {
            val poly = drawn(route)
            val cum = RouteProjection.cumulative(poly)
            val guide = if (poly === route.polyline) cum else RouteProjection.cumulative(route.polyline)
            val g = guide.lastOrNull() ?: 0.0
            val scale = if (poly === route.polyline || g <= 0.0 || cum.isEmpty()) 1.0 else cum.last() / g
            return CarLine(route, poly, cum, scale)
        }
    }
}

/** The drive's [CarLine], made once per route for the main screen's map and the cluster's. Main
 *  thread only. */
class CarRouteLine {
    private var held: CarLine? = null

    internal fun of(route: Route): CarLine {
        val last = held
        if (last != null && last.route === route) return last
        // A re-check's copy with new traffic keeps the line: smoothing a whole route is main-thread work.
        val next = if (last != null && CarLine.sameGeometry(last.route, route)) last.withRoute(route) else CarLine.of(route)
        held = next
        return next
    }
}
