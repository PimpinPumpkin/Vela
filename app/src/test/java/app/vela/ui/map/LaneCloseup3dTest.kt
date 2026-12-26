package app.vela.ui.map

import app.vela.core.data.PaintedRoads
import app.vela.core.model.Lane
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.nav.LaneFinder
import app.vela.core.nav.RouteProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A one-way street of three lanes going east to a crossing street, painted by [PaintedRoads], with the route turning right there. */
class LaneCloseup3dTest {
    private val ky = 111_320.0
    private val kx = ky * Math.cos(Math.toRadians(LAT))
    private fun at(x: Double, y: Double) = LatLng(LAT + y / ky, LNG + x / kx)

    private val route = listOf(at(-600.0, 0.0), at(0.0, 0.0), at(0.0, -300.0))
    private val cum = RouteProjection.cumulative(route)

    private fun turn(vararg valid: Boolean, type: ManeuverType = ManeuverType.TURN_RIGHT) =
        Maneuver(type, "Turn right", at(0.0, 0.0), 300.0, 30.0, lanes = valid.map { Lane(listOf("straight"), it) })

    private val marks = PaintedRoads.build(
        listOf(
            PaintedRoads.Way(mapOf("highway" to "primary", "oneway" to "yes", "lanes" to "3", "name" to "A Street"), listOf(at(-600.0, 0.0), at(-12.0, 0.0), at(0.0, 0.0), at(300.0, 0.0))),
            PaintedRoads.Way(mapOf("highway" to "secondary", "lanes" to "2", "name" to "B Street"), listOf(at(0.0, 300.0), at(0.0, 0.0), at(0.0, -300.0))),
        ),
        listOf(PaintedRoads.Node(mapOf("highway" to "crossing", "crossing" to "marked"), at(-12.0, 0.0))),
    ).map { PaintedRoadsLayer.feature(it) }

    private fun find(vararg valid: Boolean): LaneFinder.Result {
        val a = LaneCloseup3d.approachOf(turn(*valid), 600.0, null, route, cum)!!
        val (lines, stops) = LaneCloseup3d.paint(marks)
        return LaneFinder.find(a.line, a.turnAt, a.valid, lines, stops)
    }

    @Test fun `the right lane is filled up to the crosswalk`() {
        val r = find(false, false, true)
        assertNull(r.reason, r.reason)
        assertEquals(3, r.paintLanes)
        val ring = r.highlight.single()
        val across = ring.map { (it.lat - LAT) * ky }
        val along = ring.map { (it.lng - LNG) * kx }
        // The street paint cuts such a street to 12.2 m, so its lanes are 4.1 m wide: with the route line in the middle the right one runs from 2.05 to 6.2 m right of it.
        assertTrue("$across", across.all { it in -6.4..-1.9 })
        assertTrue("$along", along.max() in -15.0..-12.0 && along.min() < -55.0)
    }

    @Test fun `a lane count the paint does not show fills nothing`() {
        assertNotNull(find(false, true).reason)
        assertTrue(find(true, false, false, false).highlight.isEmpty())
    }

    @Test fun `an approach needs a choice of lanes and room`() {
        assertNull(LaneCloseup3d.approachOf(turn(true, true), 600.0, null, route, cum))
        assertNull(LaneCloseup3d.approachOf(turn(true), 600.0, null, route, cum))
        assertNull(LaneCloseup3d.approachOf(turn(false, true, type = ManeuverType.CONTINUE), 600.0, null, route, cum))
        assertNull("right after another turn", LaneCloseup3d.approachOf(turn(false, true), 600.0, 560.0, route, cum))
        val a = LaneCloseup3d.approachOf(turn(false, true), 600.0, 500.0, route, cum)!!
        assertEquals("not back round the turn before it", 85.0, a.turnAt, 0.5)
        assertEquals("east", 90.0, a.heading, 0.5)
    }

    private companion object {
        const val LAT = 38.545
        const val LNG = -121.74
    }
}
