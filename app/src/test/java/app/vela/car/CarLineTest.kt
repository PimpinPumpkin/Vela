package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TrafficSpan
import app.vela.core.model.destinationPoint
import app.vela.core.model.distanceTo
import app.vela.core.nav.NavState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

/** The car draws the phone's drawn line, on the roads' middle, and carries guidance onto it. */
class CarLineTest {
    private val start = LatLng(38.5449, -121.7405)
    // Google's line, 3 m north of the road's middle, and the road's middle, a little longer.
    private val google = listOf(start.destinationPoint(3.0, 0.0), start.destinationPoint(1_000.0, 90.0).destinationPoint(3.0, 0.0))
    private val road = listOf(start, start.destinationPoint(500.0, 90.0), start.destinationPoint(1_010.0, 90.0))

    private fun route(draw: List<LatLng>?, spans: List<TrafficSpan> = emptyList()) =
        Route(google, emptyList(), 1_000.0, 60.0, null, trafficSpans = spans, drawPolyline = draw)

    @Test fun `the drawn line is the road's middle, not Google's line`() {
        val line = CarLine.of(route(road))
        assertEquals(0.0, line.poly.first().distanceTo(start), 0.01)
        assertEquals(1_010.0, line.total, 0.5)
        assertEquals(1.01, line.scale, 1e-3)
    }

    @Test fun `with no drawn line it is the router's line`() {
        val line = CarLine.of(route(null))
        assertEquals(google, line.poly)
        assertEquals(1.0, line.scale, 1e-9)
    }

    @Test fun `guidance progress and traffic land on the drawn line by the ratio of the lengths`() {
        val line = CarLine.of(route(road, listOf(TrafficSpan(2, 400.0, 100.0))))
        assertEquals(404.0, line.spans.single().startMeters, 0.5)
        assertEquals(101.0, line.spans.single().lengthMeters, 0.5)
        // The arrow 3 m off the road's middle, with guidance 600 m along Google's line.
        val shown = start.destinationPoint(606.0, 90.0).destinationPoint(3.0, 0.0)
        val cut = CarRouteCut.at(line.poly, line.cum, shown, NavState(traveledM = 600.0), line.scale)
        assertEquals(606.0, cut.meters, 0.5)
        assertTrue(cut.point.distanceTo(start.destinationPoint(606.0, 90.0)) < 0.5)
    }

    @Test fun `a copy with new traffic keeps the line and takes the new spans`() {
        val first = route(road, listOf(TrafficSpan(2, 400.0, 100.0)))
        val line = CarLine.of(first)
        val swapped = first.copy(trafficSpans = listOf(TrafficSpan(3, 100.0, 50.0)))
        assertTrue(CarLine.sameGeometry(first, swapped))
        val next = line.withRoute(swapped)
        assertSame(line.poly, next.poly)
        assertEquals(3, next.spans.single().level)
        assertEquals(100.0 * line.scale, next.spans.single().startMeters, 1e-9)
        assertFalse(CarLine.sameGeometry(first, route(null)))
        assertFalse(CarLine.sameGeometry(null, first))
    }

    @Test fun `both of the car's maps get one line per route, and new traffic keeps it`() {
        val shared = CarRouteLine()
        val first = route(road)
        val line = shared.of(first)
        assertSame(line, shared.of(first))
        val traffic = shared.of(first.copy(trafficSpans = listOf(TrafficSpan(3, 100.0, 50.0))))
        assertSame(line.poly, traffic.poly)
        assertEquals(3, traffic.spans.single().level)
        assertEquals(google, shared.of(route(null)).poly)
    }
}
