package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class DrawnLinesTest {
    private fun line(k: Int) = List(12) { i -> LatLng(38.54 + i * 0.001 + k * 0.01, -121.74 + (if (i % 3 == 0) 0.0004 else 0.0)) }
    private fun route(p: List<LatLng>, draw: List<LatLng>? = null) = Route(p, emptyList(), 1000.0, 100.0, null, drawPolyline = draw)

    @Test fun `a line is made once and is the smoothed one`() {
        val raw = line(0)
        val drawn = DrawnLines.of(raw)
        assertEquals(RouteSmoothing.roundBends(RouteSmoothing.removeZigzags(RouteSmoothing.straightenCircles(raw))), drawn)
        assertSame(drawn, DrawnLines.of(raw))
        assertNotSame(drawn, DrawnLines.of(raw.toList())) // another list is another line
    }

    @Test fun `a route made ahead is read, its own drawing line first`() {
        val r = route(line(1), draw = line(2))
        DrawnLines.warm(listOf(r))
        assertSame(DrawnLines.of(r.drawPolyline!!), DrawnLines.of(DrawnLines.rawOf(r)))
        assertSame(r.polyline, DrawnLines.rawOf(r.copy(drawPolyline = null)))
    }

    @Test fun `the oldest are let go`() {
        val first = line(3)
        val drawn = DrawnLines.of(first)
        repeat(12) { DrawnLines.of(line(4 + it)) }
        assertNotSame(drawn, DrawnLines.of(first))
    }

    @Test fun `nothing to smooth is given back`() {
        assertEquals(emptyList<LatLng>(), DrawnLines.of(emptyList()))
    }
}
