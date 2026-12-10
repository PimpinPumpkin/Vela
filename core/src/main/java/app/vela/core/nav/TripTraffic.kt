package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TrafficGrade

/**
 * The traffic grade of the trip still ahead of the car: the color of the drive bar's time left
 * and of the car's (SPEC 4.8, colors). [Route.trafficGrade] grades the whole route as it was
 * fetched, so once a slow stretch was behind the car the time stayed amber to the end. One
 * function for the phone and the car ([grade]).
 */
object TripTraffic {
    /** A re-check's figures for the trip ahead are graded for this long after they came: the
     *  re-checks come every 120 s spread by a quarter (150 s at most), so on a steady cadence the
     *  next figure lands before the last one ages out, with 30 s for its fetch. Past it a re-check
     *  failed or was skipped (off route, an offer on screen, re-checks off, the last 1.5 km), and the
     *  figure is for road the car may have left behind: 3 minutes is 5.4 km at 30 m/s. */
    const val FRESH_MS = 180_000L

    /**
     * The live and typical figures for the trip from where the car was, out of a re-check's route
     * that keeps to the line being driven ([NavSession]): [ratio] of the live time over the
     * typical one and the [delaySeconds] the traffic adds. [line] is the line they are for (the
     * route's polyline, by identity: a new route has its own figures) and [atMs] the boot-clock
     * time they came.
     */
    data class Ahead(val ratio: Double, val delaySeconds: Double, val atMs: Long, val line: List<LatLng>)

    /** A grade with the figures it came from, and where they came from, for the trip notes. */
    data class Graded(val grade: TrafficGrade?, val ratio: Double?, val delaySeconds: Double?, val source: String)

    /** Where the figures came from ([Graded.source]). */
    const val FROM_RECHECK = "re-check"
    const val FROM_ROUTE = "route"
    const val FROM_ROUTE_CLEAR = "route, no stretches ahead"
    const val NONE = "none"

    /**
     * The grade of the trip ahead on [route] with the car [traveledM] along it and [remainingM]
     * left: from [ahead] while it is for this line and under [FRESH_MS] old at [nowMs]; else from
     * the route's own figures, its added time scaled to the share of the route still ahead, and
     * never above light with no congestion stretch ahead of the car ([Route.stretchesAhead]). No
     * grade (a white time) when the route has no live traffic, nor when the traffic is [stale],
     * though the figures stay for the trip notes.
     */
    fun grade(route: Route?, ahead: Ahead?, traveledM: Double, remainingM: Double, nowMs: Long, stale: Boolean): Graded {
        val g = figures(route, ahead, traveledM, remainingM, nowMs)
        return if (stale) g.copy(grade = null) else g
    }

    private fun figures(route: Route?, ahead: Ahead?, traveledM: Double, remainingM: Double, nowMs: Long): Graded {
        val ratio = route?.trafficRatio ?: return Graded(null, null, null, NONE)
        if (ahead != null && ahead.line === route.polyline && nowMs - ahead.atMs in 0..FRESH_MS) {
            return Graded(TrafficGrade.of(ahead.ratio, ahead.delaySeconds), ahead.ratio, ahead.delaySeconds, FROM_RECHECK)
        }
        val share = if (route.distanceMeters > 0.0) (remainingM / route.distanceMeters).coerceIn(0.0, 1.0) else 1.0
        val delay = (route.trafficDelaySeconds ?: 0.0) * share
        val g = TrafficGrade.of(ratio, delay)
        if (route.stretchesAhead(traveledM) == 0 && g != null && g > TrafficGrade.LIGHT) {
            return Graded(TrafficGrade.LIGHT, ratio, delay, FROM_ROUTE_CLEAR)
        }
        return Graded(g, ratio, delay, FROM_ROUTE)
    }
}
