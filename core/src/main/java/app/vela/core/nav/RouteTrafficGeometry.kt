package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TrafficSpan

/** Route-space data for one renderer. Screen coordinates depend on the snapshot. */
class RouteTrafficGeometry {
    private var line: Pair<List<LatLng>, DoubleArray>? = null
    private var traffic: Pair<List<TrafficSpan>, ByteArray>? = null

    /** Drop replaced inputs without building arrays for a paused or finished drive. */
    fun retainOnly(route: Route?) {
        if (line?.first !== route?.polyline) {
            line = null
            traffic = null
        } else if (traffic?.first !== route?.trafficSpans) {
            traffic = null
        }
    }

    fun metersFor(route: Route): DoubleArray {
        retainOnly(route)
        return line?.second ?: RouteProjection.cumulative(route.polyline).also { line = route.polyline to it }
    }

    /** One level per segment. Zero leaves the free-flow line showing. */
    fun levelsFor(route: Route): ByteArray {
        val meters = metersFor(route)
        traffic?.let { return it.second }
        val levels = ByteArray(meters.lastIndex.coerceAtLeast(0))

        fun firstMidpointAtOrAfter(at: Double): Int {
            var lo = 0
            var hi = levels.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if ((meters[mid] + meters[mid + 1]) / 2.0 < at) lo = mid + 1 else hi = mid
            }
            return lo
        }

        // Fill backward through the input so the first matching span wins an overlap.
        val spans = route.trafficSpans
        for (i in spans.indices.reversed()) {
            val span = spans[i]
            val start = firstMidpointAtOrAfter(span.startMeters)
            val end = firstMidpointAtOrAfter(span.startMeters + span.lengthMeters)
            if (start < end) levels.fill(span.level.coerceIn(1, 3).toByte(), start, end)
        }
        traffic = spans to levels
        return levels
    }
}
