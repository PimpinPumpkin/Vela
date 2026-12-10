package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.TrafficGrade
import app.vela.core.model.TrafficSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The time left is colored by the trip still ahead ([TripTraffic]): a 10 km drive east from the
 * Davis fixture whose one jam lies 1 to 3 km in, fetched 20% slow with 6 minutes added.
 */
class TripTrafficTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double) = LatLng(lat, lng0 + eastM / mPerDegLng)

    private fun route(typicalS: Double, liveS: Double?, spans: List<TrafficSpan>): Route {
        val poly = (0..1000).map { at(it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", poly.first(), 10_000.0, typicalS),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(10_000.0, typicalS, liveS, ms)), 10_000.0, typicalS, liveS, trafficSpans = spans)
    }

    private val jam = listOf(TrafficSpan(2, 1_000.0, 2_000.0))
    private val slow = route(1_800.0, 2_160.0, jam) // x1.20, 360 s added

    private fun grade(r: Route, traveledM: Double, ahead: TripTraffic.Ahead? = null, nowMs: Long = 0L, stale: Boolean = false) =
        TripTraffic.grade(r, ahead, traveledM, r.distanceMeters - traveledM, nowMs, stale)

    @Test fun `before the jam the trip ahead is moderate`() {
        val g = grade(slow, 500.0)
        assertEquals(TrafficGrade.MODERATE, g.grade)
        assertEquals(TripTraffic.FROM_ROUTE, g.source)
        // The added time is the route's, scaled to what is left: 360 s over 95% of the route.
        assertEquals(342.0, g.delaySeconds!!, 0.5)
    }

    @Test fun `passing the only jam turns the grade light`() {
        val g = grade(slow, 3_500.0)
        assertEquals(TrafficGrade.LIGHT, g.grade)
        assertEquals(TripTraffic.FROM_ROUTE_CLEAR, g.source)
        // The whole route still grades moderate: it was fetched with the jam ahead.
        assertEquals(TrafficGrade.MODERATE, slow.trafficGrade)
    }

    @Test fun `near the end the added time scaled to what is left is too little for amber`() {
        val stillJammed = route(1_800.0, 2_160.0, listOf(TrafficSpan(2, 1_000.0, 8_900.0)))
        // 9 km in with a stretch still ahead: 36 s of the 360 s are left, under the 120 s floor.
        assertEquals(TrafficGrade.LIGHT, grade(stillJammed, 9_000.0).grade)
        assertEquals(TripTraffic.FROM_ROUTE, grade(stillJammed, 9_000.0).source)
    }

    @Test fun `a re-check showing new delay ahead turns it moderate`() {
        val clear = route(1_800.0, 1_850.0, emptyList()) // x1.03: light
        assertEquals(TrafficGrade.LIGHT, grade(clear, 4_000.0).grade)
        val ahead = TripTraffic.Ahead(1.3, 300.0, atMs = 1_000L, line = clear.polyline)
        val g = grade(clear, 4_000.0, ahead, nowMs = 61_000L)
        assertEquals(TrafficGrade.MODERATE, g.grade)
        assertEquals(TripTraffic.FROM_RECHECK, g.source)
        assertEquals(300.0, g.delaySeconds!!, 0.0)
    }

    @Test fun `stale figures fall back to the route's`() {
        val clear = route(1_800.0, 1_850.0, emptyList())
        val ahead = TripTraffic.Ahead(1.3, 300.0, atMs = 1_000L, line = clear.polyline)
        // Past FRESH_MS the re-check's figures are not for the road ahead any more.
        val old = grade(clear, 4_000.0, ahead, nowMs = 1_000L + TripTraffic.FRESH_MS + 1)
        assertEquals(TrafficGrade.LIGHT, old.grade)
        assertEquals(TripTraffic.FROM_ROUTE, old.source)
        assertEquals(TripTraffic.FROM_RECHECK, grade(clear, 4_000.0, ahead, nowMs = 1_000L + TripTraffic.FRESH_MS).source)
        // Figures for another line (a route since swapped) are not this route's.
        val other = TripTraffic.Ahead(1.3, 300.0, atMs = 1_000L, line = ArrayList(clear.polyline))
        assertEquals(TripTraffic.FROM_ROUTE, grade(clear, 4_000.0, other, nowMs = 2_000L).source)
    }

    @Test fun `no grade when the traffic is stale or the route has none`() {
        assertNull(grade(slow, 500.0, stale = true).grade)
        // The figures stay for the trip notes.
        assertEquals(1.2, grade(slow, 500.0, stale = true).ratio!!, 1e-9)
        assertNull(grade(route(1_800.0, null, jam), 500.0).grade)
    }
}
