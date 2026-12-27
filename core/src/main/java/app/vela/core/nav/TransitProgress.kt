package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import app.vela.core.model.distanceTo
import kotlin.math.cos
import kotlin.math.hypot

/** Stop warnings and the live position on a transit itinerary (#880). */
object TransitProgress {
    const val ALERT_M = 600.0
    const val OFF_ROUTE_M = 5_000.0
    const val CATCHUP_M = 250.0

    /** The timeline counts all stops, including stops without a known location. */
    data class LiveRideProgress(
        val stopIndex: Int,
        val segmentFraction: Float,
        val stopCount: Int,
        val stopsLeft: Int,
        val nextIsYours: Boolean,
        val nearestStopName: String?,
    )

    private fun stops(step: TransitStep) = buildList<TransitStopTime>(step.intermediateStops.size + 2) {
        step.boardStop?.let { add(it) }
        addAll(step.intermediateStops)
        step.alightStop?.let { add(it) }
    }

    /** Count from the nearest stop, even when a ride doubles back on itself. */
    fun stopsLeft(step: TransitStep, here: LatLng?): Int? {
        if (step.line == null) return null
        if (here == null) return step.numStops
        val located = stops(step).filter { it.location != null }
        return if (located.size < 2) step.numStops else remaining(located, here)
    }

    private fun remaining(stops: List<TransitStopTime>, here: LatLng) =
        stops.lastIndex - stops.indices.minBy { here.distanceTo(stops[it].location!!) }

    /** Without intermediate stops the warning comes within [ALERT_M] of the alighting stop. */
    fun nextIsYours(step: TransitStep, here: LatLng?): Boolean {
        if (step.line == null || here == null) return false
        val located = stops(step).filter { it.location != null }
        if (located.size >= 3) return remaining(located, here) == 1
        val end = step.alightStop?.location ?: return false
        return here.distanceTo(end) <= ALERT_M
    }

    /** Snap the live dot to a station within the first or last 8% of a segment. */
    fun ridePosition(step: TransitStep, here: LatLng?): LiveRideProgress? {
        if (step.line == null || here == null) return null
        val p = Projection(step, here)
        if (p.located.size < 2 || p.distance > OFF_ROUTE_M) return null
        val nearest = if (p.fraction >= 0.5f) p.segment + 1 else p.segment
        val snapped = p.fraction <= 0.08f || p.fraction >= 0.92f
        return LiveRideProgress(
            stopIndex = p.located[if (snapped) nearest else p.segment],
            segmentFraction = if (snapped) 0f else p.fraction,
            stopCount = p.all.size,
            stopsLeft = p.located.lastIndex - nearest,
            nextIsYours = nextIsYours(step, here),
            nearestStopName = p.all[p.located[nearest]].name,
        )
    }

    /** Catch up only after leaving the current leg and passing a later ride's boarding point. */
    fun locateForwardLeg(steps: List<TransitStep>, here: LatLng?, currentIndex: Int): Int? {
        if (here == null || currentIndex !in steps.indices || currentIndex == steps.lastIndex) return null
        if (Projection(steps[currentIndex], here).distance <= CATCHUP_M) return null
        for (i in currentIndex + 1..steps.lastIndex) {
            if (steps[i].line == null) continue
            val p = Projection(steps[i], here)
            if (p.distance <= CATCHUP_M && p.segment + p.fraction >= 0.25f) return i
        }
        return null
    }

    /** Nearest segment in local meters. Keep the first on ties at a stop. */
    private class Projection(step: TransitStep, val here: LatLng) {
        val all = if (step.line == null) emptyList() else stops(step)
        val located = all.indices.filter { all[it].location != null }
        var distance = Double.MAX_VALUE
        var segment = 0
        var fraction = 0f

        init {
            if (step.line == null) {
                val a = step.walkFrom
                val b = step.walkTo
                if (a != null && b != null) consider(a, b, 0)
                else (a ?: b)?.let { distance = here.distanceTo(it) }
            } else if (located.size == 1) {
                distance = here.distanceTo(all[located[0]].location!!)
            } else {
                for (i in 0 until located.lastIndex) consider(all[located[i]].location!!, all[located[i + 1]].location!!, i)
            }
        }

        private fun consider(a: LatLng, b: LatLng, index: Int) {
            val scale = 111_320.0 * cos(Math.toRadians((a.lat + b.lat) * 0.5))
            val bx = (b.lng - a.lng) * scale
            val by = (b.lat - a.lat) * 111_320.0
            val px = (here.lng - a.lng) * scale
            val py = (here.lat - a.lat) * 111_320.0
            val len2 = bx * bx + by * by
            val t = if (len2 <= 1e-6) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
            val d = hypot(px - t * bx, py - t * by)
            if (d < distance) {
                distance = d
                segment = index
                fraction = t.toFloat()
            }
        }
    }
}
