package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route

/**
 * Where a stop added during a drive goes among the stops still ahead: where the road reaches it.
 *
 * A place found along the route is priced against the stretch it sits on
 * ([app.vela.core.data.AlongRouteDetour]). Put last instead, a gas station before the first stop
 * sent the car on to every stop and back.
 */
object StopOrder {
    /**
     * The index in [stops] (the stops still ahead, in order) the place at [at] is inserted before:
     * the first stop whose mark on [route] lies past the place, or the end. Only the road past
     * [traveledM] counts, so a place beside a road the route uses twice takes the pass ahead of
     * the car. A stop with no mark is not on this route (an edit whose route has not landed) and
     * says nothing about the order.
     */
    fun slot(route: Route?, traveledM: Double, stops: List<LatLng>, at: LatLng): Int {
        if (route == null || stops.isEmpty() || route.polyline.size < 2) return stops.size
        val ahead = app.vela.core.data.RouteCorridor.ahead(route.polyline, traveledM)
        val along = RouteProjection.alongMeters(ahead, RouteProjection.cumulative(ahead), at, Double.MAX_VALUE) ?: return stops.size
        val mark = traveledM.coerceAtLeast(0.0) + along
        val i = NavEngine.stopMarks(route, stops).indexOfFirst { it != null && it > mark }
        return if (i < 0) stops.size else i
    }
}
