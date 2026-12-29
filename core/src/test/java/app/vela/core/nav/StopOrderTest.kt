package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StopOrderTest {
    // Due east through Davis, a vertex about every 440 m, some 13 km.
    private val line = (0..30).map { LatLng(38.5449, -121.8000 + it * 0.005) }
    private val route = route(line)
    private fun route(l: List<LatLng>) = Route(polyline = l, legs = emptyList(), distanceMeters = 13_000.0, durationSeconds = 900.0, durationInTrafficSeconds = null)
    private fun at(i: Int, north: Double = 0.0) = LatLng(38.5449 + north, -121.8000 + i * 0.005)

    @Test fun aPlaceGoesWhereTheRoadReachesIt() {
        val stops = listOf(at(10), at(20))
        assertEquals(0, StopOrder.slot(route, 0.0, stops, at(5, 0.002)))
        assertEquals(1, StopOrder.slot(route, 0.0, stops, at(15, -0.004)))
        assertEquals(2, StopOrder.slot(route, 0.0, stops, at(25)))
    }

    @Test fun withNoStopsOrNoRouteItGoesLast() {
        assertEquals(0, StopOrder.slot(route, 0.0, emptyList(), at(5)))
        assertEquals(1, StopOrder.slot(null, 0.0, listOf(at(10)), at(5)))
    }

    @Test fun aStopTheRouteDoesNotReachYetSaysNothingAboutTheOrder() {
        // The first stop was only just added and its route has not landed; the second is on the line.
        val stops = listOf(at(2, 0.05), at(20))
        assertEquals(1, StopOrder.slot(route, 0.0, stops, at(15)))
        assertEquals(1, StopOrder.slot(route, 0.0, listOf(at(2, 0.05)), at(15)))
    }

    @Test fun aRoadUsedTwiceCountsFromTheCar() {
        // Out to the east and back: the place is beside both passes, the stop at the far end.
        val there = route(line + line.reversed().drop(1))
        val end = listOf(line.last())
        assertEquals(0, StopOrder.slot(there, 0.0, end, at(10)))
        // The car has passed the place on the way out, so it is reached on the way back.
        val past = RouteProjection.cumulative(there.polyline)[15]
        assertEquals(1, StopOrder.slot(there, past, end, at(10)))
    }

    @Test fun aPickedPlaceThatCostsNothingSaysSo() {
        assertEquals(0, DetourEstimate.minutesFor(1_000.0, 1_010.0))
        assertEquals(0, DetourEstimate.minutesFor(1_000.0, 960.0))
        assertEquals(3, DetourEstimate.minutesFor(1_000.0, 1_180.0))
        assertNull(DetourEstimate.minutesFor(1_000.0, 800.0))
        assertNull(DetourEstimate.minutesFor(0.0, 800.0))
        assertNull(DetourEstimate.minutesFor(1_000.0, 20_000.0))
    }
}
