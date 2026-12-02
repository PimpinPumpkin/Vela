package app.vela.core.nav

import app.vela.core.model.Route

/** Live and typical times for the course being driven. A same-road recheck starts at the
 * request fix, so its leg distances cover only the line after [originM]. */
class EtaTraffic internal constructor(route: Route, private val originM: Double = 0.0) {
    val destinationRatio = route.trafficRatio?.takeIf { !route.isOffline && it.isFinite() && it > 0.0 }
    private val legs = if (route.isOffline) emptyList() else route.legTimes

    fun stopRatio(traveledM: Double, stopDistanceM: Double, lineEndM: Double): Double? {
        val length = lineEndM - originM
        val from = traveledM - originM
        if (legs.size < 2 || !length.isFinite() || length <= 0.0 || from !in 0.0..<length ||
            !stopDistanceM.isFinite() || stopDistanceM <= 0.0 ||
            legs.any { !it.distanceMeters.isFinite() || it.distanceMeters <= 0.0 }) return null
        val last = NavEngine.legEndingAt(legs, length, from + stopDistanceM)
        if (last < 0) return null
        val start = from / length * legs.sumOf { it.distanceMeters }
        var pos = 0.0
        var typical = 0.0
        var live = 0.0
        for (i in 0..last) {
            val leg = legs[i]
            pos += leg.distanceMeters
            if (pos <= start) continue
            val seconds = leg.trafficSeconds ?: return null
            if (!seconds.isFinite() || seconds <= 0.0 || !leg.typicalSeconds.isFinite() || leg.typicalSeconds <= 0.0) return null
            // Part of a single leg has its exact ratio, including at a color threshold.
            if (i == last && typical == 0.0) return ratio(seconds, leg.typicalSeconds)
            val fraction = ((pos - start) / leg.distanceMeters).coerceAtMost(1.0)
            typical += leg.typicalSeconds * fraction
            live += seconds * fraction
        }
        return ratio(live, typical)
    }

    private fun ratio(live: Double, typical: Double) = (live / typical).takeIf { it.isFinite() && it > 0.0 }
}
