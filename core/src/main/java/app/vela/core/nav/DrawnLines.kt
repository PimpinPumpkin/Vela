package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route

/**
 * The line a route is drawn along: its own ([Route.drawPolyline], else [Route.polyline]) with a
 * traffic circle's bulge straightened, digitizing wobbles dropped and the bends rounded. Smoothing a
 * line across a city takes a frame or more, and the map asks for it while it lays out the screen, so
 * the last [KEPT] are remembered and whoever fetches a route has it made ahead ([warm]) on a worker
 * thread. Kept by the list itself, not by what is in it: a route's line never changes in place.
 */
object DrawnLines {
    private const val KEPT = 12
    private val made = ArrayDeque<Pair<List<LatLng>, List<LatLng>>>()

    fun rawOf(route: Route): List<LatLng> = route.drawPolyline?.takeIf { it.size >= 2 } ?: route.polyline

    fun of(raw: List<LatLng>): List<LatLng> {
        if (raw.size < 2) return raw
        kept(raw)?.let { return it }
        val drawn = runCatching {
            // Google gives some points twice, and a side of no length has no direction to round.
            val once = if ((1 until raw.size).any { raw[it] == raw[it - 1] }) raw.filterIndexed { i, p -> i == 0 || p != raw[i - 1] } else raw
            RouteSmoothing.roundBends(RouteSmoothing.removeZigzags(RouteSmoothing.straightenCircles(once)))
        }.getOrNull()?.takeIf { it.size >= 2 } ?: raw
        return synchronized(made) {
            // Two threads can make the same line; the map keys on the list, so one answer wins.
            kept(raw) ?: drawn.also {
                made.addLast(raw to drawn)
                while (made.size > KEPT) made.removeFirst()
            }
        }
    }

    /** The line drawn for [route], nothing without one. */
    fun of(route: Route?): List<LatLng> = if (route == null) emptyList() else of(rawOf(route))

    /** The answer for [raw] when there is one, which then is the last to go. */
    private fun kept(raw: List<LatLng>): List<LatLng>? = synchronized(made) {
        made.firstOrNull { it.first === raw }?.also { if (made.last() !== it) { made.remove(it); made.addLast(it) } }?.second
    }

    /** Make the lines of [routes] now, on the caller's thread. */
    fun warm(routes: List<Route>) = routes.forEach { of(rawOf(it)) }
}
