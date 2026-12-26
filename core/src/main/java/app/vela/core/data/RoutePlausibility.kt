package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo

/**
 * Drops a drive, walk or ride that cannot be real for the ends it was asked for (SPEC 4.1). A
 * router puts each end on the nearest road of its own map, however far that is: asked for a drive
 * from California to Rome, the open router gave one from Lisbon to Rome, with a time and a Start
 * button. Transit and a route without a line are not judged.
 */
object RoutePlausibility {
    /** How far a route may start or end from where it was asked to: real ends are off the road too, a
     *  trailhead, a marina, a farm. */
    fun slackM(mode: TravelMode): Double = if (mode == TravelMode.DRIVE) 25_000.0 else 5_000.0

    /** No route is shorter than the straight line, but for rounding and the ends. */
    private const val STRAIGHT_SHARE = 0.9

    /** Nor does any beat this over the straight line. */
    private const val MAX_KMH = 140.0

    fun plausible(route: Route, origin: LatLng, dest: LatLng, mode: TravelMode): Boolean {
        val line = route.polyline
        if (mode == TravelMode.TRANSIT || line.size < 2) return true
        val slack = slackM(mode)
        if (line.first().distanceTo(origin) > slack || line.last().distanceTo(dest) > slack) return false
        val straight = origin.distanceTo(dest)
        if (route.distanceMeters > 0.0 && route.distanceMeters < straight * STRAIGHT_SHARE - 2 * slack) return false
        val seconds = route.durationInTrafficSeconds ?: route.durationSeconds
        return seconds <= 0.0 || straight / seconds * 3.6 <= MAX_KMH
    }

    fun filter(routes: List<Route>, origin: LatLng, dest: LatLng, mode: TravelMode): List<Route> =
        if (routes.all { plausible(it, origin, dest, mode) }) routes else routes.filter { plausible(it, origin, dest, mode) }
}
