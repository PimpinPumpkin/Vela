package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import kotlin.math.cos
import kotlin.math.max

/**
 * What the "add this place as a stop?" card of a drive reads from the one route that prices it
 * (SPEC 4.11): the time to the stop, the way there for the map, and the box the camera frames.
 */
object StopOffer {
    /** The camera frames the candidate plus the route within this distance of it. */
    const val FRAME_RADIUS_M = 600.0

    /** A candidate farther than this from the priced line is not on it. */
    const val ON_ROUTE_M = 150.0

    /** The frame box never gets narrower than twice this, so a lone point does not zoom to the curb. */
    const val FRAME_MIN_HALF_SPAN_M = 100.0

    /** The steps' own times are used when they add up to this share of the route's. */
    private const val STEPS_SHARE = 0.7

    /**
     * Seconds from the start of [route] to [candidate] on it, in the traffic the route was priced
     * with. By the steps' own times, else by the share of the distance. Null when the candidate is
     * not on the line or the route has no time.
     */
    fun timeToStopSeconds(route: Route, candidate: LatLng): Double? {
        val poly = route.polyline
        val base = route.durationSeconds
        if (poly.size < 2 || base <= 0.0) return null
        val cum = RouteProjection.cumulative(poly)
        val total = cum.lastOrNull()?.takeIf { it > 0.0 } ?: return null
        val along = RouteProjection.alongMeters(poly, cum, candidate, ON_ROUTE_M) ?: return null
        val traffic = route.durationInTrafficSeconds ?: base
        val steps = route.maneuvers
        if (steps.sumOf { it.durationSeconds } >= base * STEPS_SHARE) {
            var meters = 0.0
            var seconds = 0.0
            for (m in steps) {
                val span = m.distanceMeters.coerceAtLeast(0.0)
                if (along <= meters + span || m === steps.last()) {
                    val part = if (span > 0.0) ((along - meters) / span).coerceIn(0.0, 1.0) else 1.0
                    return (seconds + part * m.durationSeconds) * traffic / base
                }
                meters += span
                seconds += m.durationSeconds
            }
        }
        return (along / total).coerceIn(0.0, 1.0) * traffic
    }

    /** The way from the car to [candidate] on the priced line [viaPolyline], ending at it. Empty
     *  when the candidate is not on the line, and the map then draws the pin alone. */
    fun previewLine(viaPolyline: List<LatLng>, candidate: LatLng): List<LatLng> {
        if (viaPolyline.size < 2) return emptyList()
        val near = viaPolyline.indices.minBy { viaPolyline[it].distanceTo(candidate) }
        val gap = viaPolyline[near].distanceTo(candidate)
        if (gap > ON_ROUTE_M) return emptyList()
        val line = viaPolyline.subList(0, near + 1)
        return if (gap > 1.0) line + candidate else line.toList()
    }

    data class FrameBox(val minLat: Double, val maxLat: Double, val minLng: Double, val maxLng: Double)

    /** The candidate and the points of [routePolyline] near it, never narrower than [FRAME_MIN_HALF_SPAN_M] allows. */
    fun frameBox(candidate: LatLng, routePolyline: List<LatLng>): FrameBox {
        val pts = routePolyline.filter { it.distanceTo(candidate) <= FRAME_RADIUS_M } + candidate
        val minLat = pts.minOf { it.lat }; val maxLat = pts.maxOf { it.lat }
        val minLng = pts.minOf { it.lng }; val maxLng = pts.maxOf { it.lng }
        val halfLat = max((maxLat - minLat) / 2.0, FRAME_MIN_HALF_SPAN_M / 111_320.0)
        val halfLng = max((maxLng - minLng) / 2.0, FRAME_MIN_HALF_SPAN_M / (111_320.0 * cos(Math.toRadians(candidate.lat)).coerceAtLeast(0.2)))
        val lat = (minLat + maxLat) / 2.0; val lng = (minLng + maxLng) / 2.0
        return FrameBox(lat - halfLat, lat + halfLat, lng - halfLng, lng + halfLng)
    }
}
