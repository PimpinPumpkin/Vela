package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.model.destinationPoint
import app.vela.core.model.distanceTo
import app.vela.core.nav.NavState
import app.vela.core.nav.RouteProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CarRouteCutTest {
    private val start = LatLng(38.55, -121.75)
    private val east = start.destinationPoint(200.0, 90.0)
    private val line = listOf(start, east)
    private val cum = RouteProjection.cumulative(line)

    @Test fun `the paint and arrow meet between fixes on either side of the midpoint`() {
        for (m in listOf(80.0, 120.0)) {
            val onRoad = start.destinationPoint(m, 90.0)
            val displayed = onRoad.destinationPoint(5.0, 0.0)
            val cut = CarRouteCut.at(line, cum, displayed, NavState(traveledM = 100.0))
            assertEquals(m, cut.meters, 0.1)
            assertEquals(0.0, onRoad.distanceTo(cut.point), 0.1)
            assertSame(cut.point, cut.puck)
        }
    }

    @Test fun `the same asphalt on the return belongs to the later segment`() {
        val back = listOf(start, east, start, start.destinationPoint(125.0, 0.0))
        val lengths = RouteProjection.cumulative(back)
        val here = start.destinationPoint(80.0, 90.0)
        val out = CarRouteCut.at(back, lengths, here, NavState(traveledM = 75.0))
        val returning = CarRouteCut.at(back, lengths, here, NavState(traveledM = 310.0))
        assertEquals(1, out.end)
        assertEquals(80.0, out.meters, 0.1)
        assertEquals(2, returning.end)
        assertEquals(320.0, returning.meters, 0.1)
    }

    @Test fun `a deviation holds the paint at guidance progress without moving the arrow`() {
        val progress = NavState(traveledM = 80.0)
        for ((p, nav) in listOf(east.destinationPoint(60.0, 0.0) to progress, east to progress.copy(offRoute = true), null to progress)) {
            val cut = CarRouteCut.at(line, cum, p, nav)
            assertEquals(80.0, start.distanceTo(cut.point), 0.1)
            assertSame(p, cut.puck)
        }
    }
}
