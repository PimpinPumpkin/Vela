package app.vela.core.nav

import app.vela.core.data.MapDeclutter
import app.vela.core.data.TrafficControl
import app.vela.core.model.LatLng

/**
 * What the route chooser says about each route beside its time (SPEC 4.9a): how many traffic lights
 * and stop signs it runs through, whether it leaves the pavement, and which of the routes earns a
 * short label. All pure, so the counting rules are pinned by tests.
 */
object RouteExtras {
    /** OSM maps one node per approach and one per carriageway of a divided road, so nodes of one
     *  kind this close together are one junction. The radius the map draws them at. */
    const val JUNCTION_CLUSTER_M = 45.0

    /** The lights of a route, one per junction: how far along the line each stands, in order. */
    fun lightsAlong(poly: List<LatLng>, onRoute: List<TrafficControl>): DoubleArray = along(poly, onRoute, TrafficControl.Kind.SIGNAL)

    /** The stop signs of a route, the same way. */
    fun stopsAlong(poly: List<LatLng>, onRoute: List<TrafficControl>): DoubleArray = along(poly, onRoute, TrafficControl.Kind.STOP)

    /** The railway level crossings of a route, the same way: the tracks of one line are one crossing. */
    fun crossingsAlong(poly: List<LatLng>, onRoute: List<TrafficControl>): DoubleArray = along(poly, onRoute, TrafficControl.Kind.RAIL_CROSSING)

    /** [onRoute] are the raw nodes the route goes through (`RouteProjection.signalIsOnRoute`,
     *  `stopIsOnRoute`). Sorted along the route first, so the answer does not depend on the order
     *  the data came in. */
    private fun along(poly: List<LatLng>, onRoute: List<TrafficControl>, kind: TrafficControl.Kind): DoubleArray {
        if (poly.size < 2) return DoubleArray(0)
        val cum = RouteProjection.cumulative(poly)
        val placed = onRoute.filter { it.kind == kind }
            .mapNotNull { c -> RouteProjection.alongMeters(poly, cum, c.loc, RouteProjection.STOP_ON_ROUTE_M)?.let { it to c.loc } }
            .sortedBy { it.first }
        return MapDeclutter.cluster(placed, JUNCTION_CLUSTER_M) { it.second }
            .map { it.members.first().first }.sorted().toDoubleArray()
    }

    /** How many of the points at [alongM] lie ahead of a car with [remainingM] left of a route
     *  [totalM] long, and no farther ahead than [withinM]. */
    fun remaining(alongM: DoubleArray, totalM: Double, remainingM: Double, withinM: Double = Double.MAX_VALUE): Int {
        if (alongM.isEmpty() || totalM <= 0.0 || remainingM.isNaN()) return 0
        val passed = (totalM - remainingM).coerceIn(0.0, totalM)
        return alongM.count { it > passed && it - passed <= withinM }
    }

    /** One matched road piece: its length and what it is paved with (Valhalla's `surface` word). */
    data class SurfaceEdge(val lengthM: Double, val surface: String?, val unpaved: Boolean)

    /** Surface words that are not pavement. */
    private val UNPAVED = setOf("compacted", "dirt", "gravel", "path", "unpaved")

    /** Pavement in poor shape (OSM `smoothness` bad to horrible): paved, but a driver should know. */
    private const val ROUGH = "paved_rough"

    /** How much of a route is unpaved and how much is rough pavement. */
    data class Surface(val unpavedM: Double, val roughM: Double)

    fun surfaceOf(edges: List<SurfaceEdge>): Surface {
        var unpaved = 0.0
        var rough = 0.0
        for (e in edges) {
            if (e.unpaved || e.surface in UNPAVED) unpaved += e.lengthM
            else if (e.surface == ROUGH) rough += e.lengthM
        }
        return Surface(unpaved, rough)
    }

    /** At least this much unpaved road and at least this share of the trip, or a gravel crossing on
     *  a paved route would raise the notice. Rough pavement is the lesser one and needs more. */
    const val UNPAVED_MIN_M = 400.0
    const val UNPAVED_MIN_SHARE = 0.02
    const val ROUGH_MIN_M = 1000.0
    const val ROUGH_MIN_SHARE = 0.05

    enum class SurfaceNote { UNPAVED, ROUGH }

    fun surfaceNote(s: Surface, totalM: Double): SurfaceNote? = when {
        s.unpavedM >= UNPAVED_MIN_M && s.unpavedM >= totalM * UNPAVED_MIN_SHARE -> SurfaceNote.UNPAVED
        s.roughM >= ROUGH_MIN_M && s.roughM >= totalM * ROUGH_MIN_SHARE -> SurfaceNote.ROUGH
        else -> null
    }

    enum class Label { SHORTEST, FEWER_LIGHTS }

    /** A route's distance must beat the next shortest by this much to be called shortest. */
    private const val SHORTEST_MARGIN_M = 100.0
    private const val SHORTEST_MARGIN_SHARE = 0.02

    /** "Fewer traffic lights": at least this share fewer than the fastest route, and at least two. */
    const val FEWER_LIGHTS_SHARE = 0.30
    private const val FEWER_LIGHTS_MIN_DIFF = 2

    /**
     * At most one label per route, for the alternatives to [baseline] (the fastest route, which
     * says so): "Shortest" for the one that is the shortest of all by a clear margin, "Fewer
     * traffic lights" for the one with the fewest when it has clearly fewer than the baseline.
     * A route that earns both gets "Shortest". [lights] is null where the count is not known.
     */
    fun labels(distancesM: List<Double>, lights: List<Int?>, baseline: Int): List<Label?> {
        val out = arrayOfNulls<Label>(distancesM.size)
        if (distancesM.size < 2 || baseline !in distancesM.indices) return out.toList()
        val shortest = distancesM.indices.minByOrNull { distancesM[it] }!!
        if (shortest != baseline) {
            val next = distancesM.indices.filter { it != shortest }.minOf { distancesM[it] }
            val gap = next - distancesM[shortest]
            if (gap >= SHORTEST_MARGIN_M && gap >= distancesM[baseline] * SHORTEST_MARGIN_SHARE) out[shortest] = Label.SHORTEST
        }
        val base = lights.getOrNull(baseline)
        if (base != null && base > 0) {
            val best = distancesM.indices
                .filter { it != baseline && lights.getOrNull(it) != null }
                .minWithOrNull(compareBy({ lights[it]!! }, { distancesM[it] }))
            if (best != null && out[best] == null) {
                val fewer = base - lights[best]!!
                if (fewer >= FEWER_LIGHTS_MIN_DIFF && fewer.toDouble() / base >= FEWER_LIGHTS_SHARE) out[best] = Label.FEWER_LIGHTS
            }
        }
        return out.toList()
    }

    /** A stable identity for a route's line, so what was worked out for it follows it through the
     *  copies the picker makes (naming an alternate swaps the object, not the way). */
    fun keyOf(poly: List<LatLng>, distanceM: Double): String = lineKey(poly) + "|" + (distanceM / 100).toInt()

    /** The part of [keyOf] that names the line alone. */
    fun lineKey(poly: List<LatLng>): String {
        if (poly.isEmpty()) return "none"
        val f = poly.first()
        val m = poly[poly.size / 2]
        val l = poly.last()
        return String.format(java.util.Locale.US, "%.4f,%.4f|%.4f,%.4f|%.4f,%.4f", f.lat, f.lng, m.lat, m.lng, l.lat, l.lng)
    }
}
