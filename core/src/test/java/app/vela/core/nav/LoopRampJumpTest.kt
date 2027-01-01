package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A loop ramp passes back beside its own entrance (user drive 2026-12-02): the far side of the
 * loop must not pull progress ahead while the car, going the other way, is still on the near side.
 * Davis fixture, in local meters.
 */
class LoopRampJumpTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun at(x: Double, y: Double) = LatLng(lat0 + y / 111_320.0, lng0 + x / mPerDegLng)

    /** East along y = 0 to x = 120, north to y = 60, west to x = 60, south down to y = 3, then
     *  east again just beside the start. The south leg passes 3 m from the first leg at x = 60. */
    private val line = listOf(at(0.0, 0.0), at(120.0, 0.0), at(120.0, 60.0), at(60.0, 60.0), at(60.0, 3.0), at(400.0, 3.0))
    private val cum = NavEngine.cumulative(line)

    @Test fun `without a course the near side of the loop loses to the far one`() {
        // The fix is 6 m off the first leg and on the south leg; the far match wins as it did.
        val (m, _) = NavEngine.projectAlong(line, cum, at(60.0, 6.0), 0.0, 600.0, anchorM = 55.0)
        assertTrue("$m", m > 200.0)
    }

    @Test fun `with the car's course the near side wins`() {
        val (m, d) = NavEngine.projectAlong(line, cum, at(60.0, 6.0), 0.0, 600.0, anchorM = 55.0, courseDeg = 90.0)
        assertEquals(60.0, m, 1.0)
        assertEquals(6.0, d, 0.5)
    }

    @Test fun `a short kink in the far side is no way past the course`() {
        // 0.7 m of sideways line where the far side passes the fix: it runs the far side's way.
        val kinked = listOf(at(0.0, 0.0), at(120.0, 0.0), at(120.0, 60.0), at(60.0, 60.0), at(60.0, 12.0), at(60.7, 12.0), at(60.7, 12.0), at(61.0, 3.0), at(400.0, 3.0))
        val (m, d) = NavEngine.projectAlong(kinked, NavEngine.cumulative(kinked), at(60.0, 12.0), 0.0, 600.0, anchorM = 55.0, courseDeg = 90.0)
        assertEquals(60.0, m, 1.0)
        assertEquals(12.0, d, 0.5)
    }

    @Test fun `a far match the car's way still counts, a GPS gap catching up`() {
        // Heading south down the far leg after a gap: the course agrees, so it is taken.
        val (m, _) = NavEngine.projectAlong(line, cum, at(60.0, 30.0), 0.0, 600.0, anchorM = 55.0, courseDeg = 180.0)
        assertTrue("$m", m > 200.0)
    }

    @Test fun `driving past the loop's entrance raises no off-route hit`() {
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", line.first(), cum.last(), 60.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive", line.last(), 0.0, 0.0),
        )
        val route = Route(line, listOf(RouteLeg(cum.last(), 60.0, 60.0, ms)), cum.last(), 60.0, 60.0)
        var state = NavState()
        var x = 0.0
        while (x <= 70.0) {
            // 6 m north of the first leg from x = 40: the side the loop comes back down.
            val y = if (x >= 40.0) 6.0 else 1.0
            state = NavEngine.update(route, state, at(x, y), true, 14.0, 2.0, 25.0, 60.0, 90.0, null, NavEngine.HEADING_MIN_MPS, trackRide = false, cornerQuiet = true).first
            assertFalse("off route at x=$x", state.offRoute)
            assertEquals("hits at x=$x", 0, state.offRouteHits)
            x += 10.0
        }
        assertTrue("${state.traveledM}", state.traveledM < 100.0)
    }
}
