package app.vela.core.data

import app.vela.core.model.Maneuver
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg

/**
 * Puts Google's ferry steps into a route whose steps came from somewhere else (SPEC 4.2). On water the open router may go round and
 * the map names nothing, so a crossing came out as a sharp turn that runs 9 miles. The reply's own step ([Route.ferrySpans]) says
 * "Take the Seattle - Bainbridge Ferry to Bainbridge Island".
 */
object FerrySteps {
    /** Steps that start this close before the crossing, or this close before its end, belong to it
     *  (the boarding turn the matcher placed a little early, the landing it placed a little late). */
    private const val FRONT_M = 25.0
    private const val BACK_M = 60.0

    fun apply(r: Route): Route {
        if (r.ferrySpans.isEmpty() || r.legs.size != 1) return r
        var ms = r.legs[0].maneuvers
        if (ms.size < 2) return r
        for (span in r.ferrySpans) {
            val starts = starts(ms)
            // Already a ferry step on this crossing (the router flagged it, or Google's steps were used).
            if (ms.indices.any { ms[it].ferry && starts[it] >= span.startMeters - BACK_M && starts[it] <= span.startMeters + span.lengthMeters }) continue
            val total = starts.last() + ms.last().distanceMeters
            val from = span.startMeters - FRONT_M
            val to = span.startMeters + span.lengthMeters - BACK_M
            val keep = ms.indices.filter { i -> i == 0 || i == ms.lastIndex || starts[i] < from || starts[i] >= to }
            val before = keep.filter { starts[it] < from || it == 0 }
            val after = keep.filter { it !in before }
            val nextAt = after.firstOrNull()?.let { starts[it] } ?: total
            val ferryStep = span.step.copy(distanceMeters = (nextAt - span.startMeters).coerceAtLeast(0.0))
            val out = ArrayList<Maneuver>()
            before.forEachIndexed { k, i ->
                val m = ms[i]
                out += if (k == before.lastIndex) m.copy(distanceMeters = (span.startMeters - starts[i]).coerceAtLeast(0.0)) else m
            }
            out += ferryStep
            after.forEach { out += ms[it] }
            ms = out
        }
        val leg = r.legs[0]
        return r.copy(legs = listOf(RouteLeg(leg.distanceMeters, leg.durationSeconds, leg.durationInTrafficSeconds, ms)))
    }

    /** Where each step starts along the line: the steps' own lengths tile it. */
    internal fun starts(ms: List<Maneuver>): DoubleArray {
        val out = DoubleArray(ms.size)
        for (i in 1 until ms.size) out[i] = out[i - 1] + ms[i - 1].distanceMeters
        return out
    }

    /** The stretches of [r]'s line on the water, one per crossing, which the map draws dashed. Empty without a ferry. */
    fun crossingLines(r: Route): List<List<app.vela.core.model.LatLng>> =
        if (r.polyline.size < 2) emptyList()
        else r.ferrySpans.map { app.vela.core.data.naming.HybridRoute.slice(r.polyline, it.startMeters, it.startMeters + it.lengthMeters) }
            .filter { it.size >= 2 }

}
