package app.vela.core.nav

import app.vela.core.data.TrafficControl
import app.vela.core.data.ValhallaRouter
import app.vela.core.model.LatLng
import app.vela.core.nav.RouteExtras.Label
import app.vela.core.nav.RouteExtras.SurfaceEdge
import app.vela.core.nav.RouteExtras.SurfaceNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The chooser's extras ([RouteExtras]): junction counts, the surface notice and the route labels. */
class RouteExtrasTest {
    private data class Counts(val lights: Int, val stops: Int)

    /** The picker's way: the drive's own tests of what is on the route, then one per junction. */
    private fun count(poly: List<LatLng>, all: List<TrafficControl>): Counts {
        val cum = RouteProjection.cumulative(poly)
        val on = all.filter { c ->
            if (c.kind == TrafficControl.Kind.STOP) RouteProjection.stopIsOnRoute(poly, cum, c.loc, c.roadBearingDeg)
            else RouteProjection.signalIsOnRoute(poly, cum, c.loc)
        }
        return Counts(RouteExtras.lightsAlong(poly, on).size, RouteExtras.stopsAlong(poly, on).size)
    }

    // A straight run east on the Davis fixture grid, about 1 km a vertex, 10 km in all.
    private val poly = (0..10).map { LatLng(38.5449, -121.7405 + it * 0.0115) }
    private val lat = 38.5449
    private fun lng(km: Double) = -121.7405 + km * 0.0115
    private fun light(la: Double, lo: Double) = TrafficControl(LatLng(la, lo), TrafficControl.Kind.SIGNAL)
    private fun stop(la: Double, lo: Double, road: Int?) = TrafficControl(LatLng(la, lo), TrafficControl.Kind.STOP, road)

    @Test fun `a signalized junction mapped as several nodes is one light`() {
        // The stop-line node, a middle-of-junction node and the departure-side node, all within 25 m
        // along the road; the other carriageway's node 20 m north is not on this route at all.
        val junction = listOf(
            light(lat, lng(2.0) - 0.0002), light(lat + 0.00003, lng(2.0)), light(lat, lng(2.0) + 0.0002),
            light(lat + 0.0002, lng(2.0)),
        )
        assertEquals(Counts(1, 0), count(poly, junction))
    }

    @Test fun `junctions far apart along the route count separately and in any input order`() {
        val nodes = listOf(light(lat, lng(6.0)), light(lat, lng(2.0)), light(lat, lng(4.0)), light(lat, lng(4.0) + 0.0001))
        assertEquals(3, count(poly, nodes).lights)
        assertEquals(3, count(poly, nodes.reversed()).lights)
    }

    @Test fun `a light on the parallel street a block over is not counted`() {
        val beside = listOf(light(lat + 0.0035, lng(3.0)), light(lat - 0.003, lng(5.0)))
        assertEquals(0, count(poly, beside).lights)
    }

    @Test fun `a four way stop is one stop sign and the cross street's own sign is not yours`() {
        // The route runs east. Two signs on the route's own road (90 degrees) and two holding the
        // cross street (0 degrees, 15 m up and down it).
        val fourWay = listOf(
            stop(lat, lng(3.0) - 0.0002, 90), stop(lat, lng(3.0) + 0.0002, 90),
            stop(lat + 0.000135, lng(3.0), 0), stop(lat - 0.000135, lng(3.0), 0),
        )
        assertEquals(Counts(0, 1), count(poly, fourWay))
    }

    @Test fun `level crossings and humps are not lights or signs`() {
        val aids = listOf(
            TrafficControl(LatLng(lat, lng(2.0)), TrafficControl.Kind.RAIL_CROSSING),
            TrafficControl(LatLng(lat, lng(3.0)), TrafficControl.Kind.SPEED_HUMP),
        )
        assertEquals(Counts(0, 0), count(poly, aids))
    }

    @Test fun `a lights node beside a stop sign node stay separate kinds`() {
        val both = listOf(light(lat, lng(2.0)), stop(lat, lng(2.0) + 0.0001, 90))
        assertEquals(Counts(1, 1), count(poly, both))
    }

    @Test fun `each light stands where the route reaches its junction, in order`() {
        val at = RouteExtras.lightsAlong(poly, listOf(light(lat, lng(5.0)), light(lat, lng(2.0) + 0.0001), light(lat, lng(2.0) - 0.0001)))
        assertEquals(2, at.size)
        assertEquals(2_000.0, at[0], 40.0)
        assertEquals(5_000.0, at[1], 60.0)
    }

    @Test fun `remaining lights count down as the car passes them, or up to the next stop`() {
        val a = doubleArrayOf(1000.0, 3000.0, 7000.0)
        val total = 10_000.0
        assertEquals(3, RouteExtras.remaining(a, total, 10_000.0))
        assertEquals(2, RouteExtras.remaining(a, total, 8_900.0))
        assertEquals(1, RouteExtras.remaining(a, total, 5_000.0))
        assertEquals(0, RouteExtras.remaining(a, total, 2_000.0))
        assertEquals(0, RouteExtras.remaining(a, total, Double.NaN))
        assertEquals(0, RouteExtras.remaining(DoubleArray(0), total, 5_000.0))
        assertEquals(3, RouteExtras.remaining(a, total, 12_000.0)) // more left than the line is long: the start
        assertEquals(1, RouteExtras.remaining(a, total, 8_900.0, withinM = 2_500.0)) // a stop at 3.6 km
    }

    // ---- surface ----

    @Test fun `trace attributes edges are read into surface pieces in meters`() {
        val json = """{"edges":[{"length":0.512,"surface":"paved_smooth"},{"length":1.4,"surface":"gravel","unpaved":true},{"length":0.2,"surface":"paved_rough"}]}"""
        val edges = ValhallaRouter.parseSurfaceEdges(json)!!
        assertEquals(3, edges.size)
        assertEquals(512.0, edges[0].lengthM, 0.01)
        assertEquals(true, edges[1].unpaved)
        val s = RouteExtras.surfaceOf(edges)
        assertEquals(1400.0, s.unpavedM, 0.01)
        assertEquals(200.0, s.roughM, 0.01)
        assertNull(ValhallaRouter.parseSurfaceEdges("""{"error":"no"}"""))
    }

    @Test fun `a short gravel crossing on a long paved route raises no notice`() {
        val s = RouteExtras.surfaceOf(listOf(SurfaceEdge(30_000.0, "paved_smooth", false), SurfaceEdge(300.0, "gravel", true)))
        assertNull(RouteExtras.surfaceNote(s, 30_300.0))
        // Long enough in meters but a sliver of a 100 km trip.
        val sliver = RouteExtras.surfaceOf(listOf(SurfaceEdge(99_000.0, "paved", false), SurfaceEdge(900.0, "dirt", false)))
        assertNull(RouteExtras.surfaceNote(sliver, 99_900.0))
    }

    @Test fun `kilometers of gravel raise the unpaved notice, rough pavement the lesser one`() {
        val gravel = RouteExtras.surfaceOf(listOf(SurfaceEdge(6_000.0, "paved", false), SurfaceEdge(2_500.0, "compacted", false)))
        assertEquals(SurfaceNote.UNPAVED, RouteExtras.surfaceNote(gravel, 8_500.0))
        val rough = RouteExtras.surfaceOf(listOf(SurfaceEdge(6_000.0, "paved", false), SurfaceEdge(2_000.0, "paved_rough", false)))
        assertEquals(SurfaceNote.ROUGH, RouteExtras.surfaceNote(rough, 8_000.0))
        // Both: the unpaved one wins, one note per route.
        val both = RouteExtras.surfaceOf(listOf(SurfaceEdge(1_000.0, "gravel", true), SurfaceEdge(3_000.0, "paved_rough", false)))
        assertEquals(SurfaceNote.UNPAVED, RouteExtras.surfaceNote(both, 9_000.0))
    }

    // ---- labels ----

    @Test fun `an alternative that is clearly the shortest is labeled shortest`() {
        // Route 0 is the fastest (the baseline); route 2 is 2.4 km shorter than anything else.
        val l = RouteExtras.labels(listOf(12_000.0, 12_400.0, 9_600.0), listOf(null, null, null), baseline = 0)
        assertEquals(listOf(null, null, Label.SHORTEST), l)
    }

    @Test fun `the fastest route is never labeled and a near tie in distance is not shortest`() {
        assertEquals(listOf<Label?>(null, null), RouteExtras.labels(listOf(8_000.0, 8_900.0), listOf(null, null), baseline = 0))
        assertEquals(listOf<Label?>(null, null), RouteExtras.labels(listOf(8_050.0, 8_000.0), listOf(null, null), baseline = 0))
    }

    @Test fun `thirty percent fewer lights earns the label, twenty nine does not`() {
        // Baseline 10 lights: 7 is exactly 30 percent fewer, 8 is 20 percent.
        assertEquals(listOf(null, Label.FEWER_LIGHTS), RouteExtras.labels(listOf(10_000.0, 10_100.0), listOf(10, 7), baseline = 0))
        assertEquals(listOf<Label?>(null, null), RouteExtras.labels(listOf(10_000.0, 10_100.0), listOf(10, 8), baseline = 0))
    }

    @Test fun `one fewer light on a short list is not clearly fewer and unknown counts never label`() {
        assertEquals(listOf<Label?>(null, null), RouteExtras.labels(listOf(5_000.0, 5_050.0), listOf(3, 2), baseline = 0))
        assertEquals(listOf<Label?>(null, null), RouteExtras.labels(listOf(10_000.0, 10_100.0), listOf(10, null), baseline = 0))
        assertEquals(listOf<Label?>(null, null), RouteExtras.labels(listOf(10_000.0, 10_100.0), listOf(null, 2), baseline = 0))
    }

    @Test fun `at most one label per option and only the alternative with the fewest lights gets it`() {
        // Route 1 is both the shortest and has fewer lights: one label, "shortest". Route 2 also has
        // few lights but route 1 has fewer, so it gets nothing.
        val l = RouteExtras.labels(listOf(15_000.0, 11_000.0, 14_000.0), listOf(12, 4, 6), baseline = 0)
        assertEquals(listOf(null, Label.SHORTEST, null), l)
        // Without the shortest case the lights label goes to the alternative with the fewest.
        val m = RouteExtras.labels(listOf(15_000.0, 15_100.0, 15_050.0), listOf(12, 6, 5), baseline = 0)
        assertEquals(listOf(null, null, Label.FEWER_LIGHTS), m)
    }

    @Test fun `a single route has no labels`() {
        assertEquals(listOf<Label?>(null), RouteExtras.labels(listOf(4_000.0), listOf(5), baseline = 0))
    }

    @Test fun `a route's key follows its geometry, not the object`() {
        assertEquals(RouteExtras.keyOf(poly, 10_020.0), RouteExtras.keyOf(poly.toList(), 10_060.0))
        assertEquals(false, RouteExtras.keyOf(poly, 10_020.0) == RouteExtras.keyOf(poly.reversed(), 10_020.0))
    }
}
