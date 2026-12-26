package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TollNote

/**
 * Showing a toll road as a choice. Google marks a route that has tolls itself
 * (`DirectionsParser.tolled`), but not the way round them. Its avoid flag gives that: asked to
 * avoid tolls, it gives a different route only when the fastest one uses a toll road. So the
 * chooser asks twice, once as usual and once with tolls avoided, and compares. An avoiding route
 * Google still marks as tolled could not avoid them, and nothing is said.
 *
 * - The avoiding route is the same way as the fastest: the fastest has no toll. Nothing is shown.
 * - It differs: the fastest probably has a toll ([TollNote.MAY_HAVE_TOLLS]) and the avoiding route
 *   has none ([TollNote.NO_TOLLS]). It joins the list if it is not already one of the routes.
 * - It came without a live time, beside routes that have one: it is no other way when it runs along
 *   a route on offer but for a few spots ([SAME_SHARE]), and as a row of its own its time is put on
 *   the trip's traffic, or the row without traffic would read as the fastest.
 *
 * The rows already carry each route's time and distance, so the comparison needs no figures of its
 * own. Pure, so the cases are unit-tested.
 */
object TollCompare {
    /** [tolledIdx] is the fastest route, which probably has tolls. [avoidingIdx] is the row that is
     *  the avoiding route, or null when it is not on offer yet and has to be added. */
    data class Plan(val tolledIdx: Int, val avoidingIdx: Int?)

    /**
     * What to say about [routes], given [avoiding], the first route Google gave with tolls avoided.
     * [sameWay] says whether the first line runs along the second (SavedRoutes.sameWay). Null when
     * there is nothing to say: no routes, an avoiding route that could not honor the avoid, or a
     * fastest route that already avoids tolls.
     */
    fun plan(
        routes: List<Route>, avoiding: Route, sameWay: (List<LatLng>, List<LatLng>) -> Boolean,
        share: (List<LatLng>, List<LatLng>) -> Double = SavedRoutes::shareOn,
    ): Plan? {
        if (routes.isEmpty() || avoiding.avoidNotHonored || avoiding.polyline.size < 2) return null
        if (avoiding.tolls == TollNote.MAY_HAVE_TOLLS) return null
        // The open router's line of a road it shares with Google can leave it at a ramp or a carriageway drawn apart.
        fun nearly(a: Route) = a.hasLiveTraffic && !avoiding.hasLiveTraffic &&
            minOf(share(a.polyline, avoiding.polyline), share(avoiding.polyline, a.polyline)) >= SAME_SHARE
        fun same(a: Route) = (sameWay(a.polyline, avoiding.polyline) && sameWay(avoiding.polyline, a.polyline)) || nearly(a)
        val fastest = routes.indices.minByOrNull { routes[it].let { r -> r.durationInTrafficSeconds ?: r.durationSeconds } } ?: return null
        if (same(routes[fastest])) return null
        return Plan(fastest, routes.indices.firstOrNull { same(routes[it]) })
    }

    /** [routes] with the tolls noted by [plan]. The avoiding route is added at the END when it was
     *  not on offer: other lists index into this one by position. */
    fun apply(routes: List<Route>, plan: Plan, avoiding: Route): List<Route> {
        val tagged = routes.mapIndexed { i, r ->
            when (i) {
                plan.avoidingIdx -> r.copy(tolls = TollNote.NO_TOLLS)
                plan.tolledIdx -> r.copy(tolls = TollNote.MAY_HAVE_TOLLS)
                else -> r
            }
        }
        return if (plan.avoidingIdx == null) tagged + onTheTripsClock(avoiding, routes[plan.tolledIdx]).copy(tolls = TollNote.NO_TOLLS) else tagged
    }

    /** [route] with a time in traffic by [other]'s delay, when only [other] has a live time. */
    internal fun onTheTripsClock(route: Route, other: Route): Route {
        val live = other.durationInTrafficSeconds ?: return route
        if (route.hasLiveTraffic || other.durationSeconds <= 0.0) return route
        return route.copy(durationInTrafficSeconds = route.durationSeconds * (live / other.durationSeconds).coerceAtLeast(1.0))
    }

    /** Two lines are one way when this much of each runs along the other. */
    const val SAME_SHARE = 0.97
}
