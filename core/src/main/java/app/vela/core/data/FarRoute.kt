package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.distanceTo

/**
 * What a FAR trip (a continent: Davis to Miami is 3,052 mi by road, 3,411 mi on foot) is not worth.
 *
 * A route that long carries 200,000+ line points and thousands of steps, and every extra built for it
 * (the other modes' chip times, the road-features regions along it, the elevation tiles, the departure
 * chart's five directions replies) is another reply of that size parsed on a 512 MB Java heap: switching
 * Drive, Walk, Drive on that trip ran the app out of memory. None of the extras says
 * anything useful on a trip that takes days, so a far trip simply does not ask for them. Ordinary trips
 * (under [FAR_M]) are untouched.
 */
object FarRoute {
    /** From this length on (straight line between the endpoints, or the route's own length) a trip is far. */
    const val FAR_M = 500_000.0

    /** True for a trip whose endpoints are [FAR_M] or more apart. */
    fun far(origin: LatLng, dest: LatLng): Boolean = origin.distanceTo(dest) >= FAR_M

    /** True for a route [FAR_M] or more long. */
    fun far(route: Route): Boolean = route.distanceMeters >= FAR_M

    /** The other modes' chip times (a full directions fetch each) are asked for ordinary trips only. */
    fun prefetchesModeEtas(origin: LatLng, dest: LatLng): Boolean = !far(origin, dest)

    /** Lights and stop signs, the surface note, the elevation line and the departure chart are for ordinary routes only. */
    fun hasExtras(route: Route): Boolean = !far(route)
}
