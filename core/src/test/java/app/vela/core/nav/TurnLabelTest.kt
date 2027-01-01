package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TurnLabelTest {
    private val start = LatLng(38.54, -121.75)
    private val rename = LatLng(38.55, -121.75) // 1,112 m on
    private val corner = LatLng(38.553, -121.75) // 334 m past the rename
    private val end = LatLng(38.553, -121.756)

    private fun steps(road: String? = "Main Street") = listOf(
        Maneuver(ManeuverType.DEPART, "", start, 1_112.0, 90.0, road = "First Street"),
        Maneuver(ManeuverType.CONTINUE, "", rename, 334.0, 30.0, road = "Second Street"),
        Maneuver(ManeuverType.TURN_LEFT, "", corner, 522.0, 40.0, road = road),
        Maneuver(ManeuverType.ARRIVE, "", end, 0.0, 0.0),
    )

    private fun state(meters: Double, step: Int = 2, ahead: Int = -1, offRoute: Boolean = false): NavSession.State {
        val route = Route(listOf(start, rename, corner, end), listOf(RouteLeg(1_968.0, 160.0, null, steps())), 1_968.0, 160.0, null)
        val nav = NavState(stepIndex = step, distanceToNextManeuver = meters, offRoute = offRoute, aheadStep = ahead)
        return NavSession.State(navigating = true, route = route, nav = nav)
    }

    @Test fun `the coming turn is labeled from the turn card's lane distance`() {
        assertEquals(2, TurnLabel.step(state(790.0), 10.0))
        assertNull(TurnLabel.step(state(810.0), 10.0))
        assertEquals(2, TurnLabel.step(state(810.0), 30.0))
    }

    @Test fun `a turn past a quiet step is labeled at its own distance`() {
        assertEquals(2, TurnLabel.step(state(400.0, step = 1, ahead = 2), 10.0))
        assertNull(TurnLabel.step(state(600.0, step = 1, ahead = 2), 10.0))
        assertNull(TurnLabel.step(state(400.0, step = 1), 10.0))
    }

    @Test fun `no label off the route, at a step with no turn, or with no drive`() {
        assertNull(TurnLabel.step(state(100.0, offRoute = true), 10.0))
        assertNull(TurnLabel.step(state(100.0, step = 3), 10.0))
        assertNull(TurnLabel.step(state(100.0).copy(navigating = false), 10.0))
        assertNull(TurnLabel.step(state(100.0).copy(paused = true), 10.0))
    }

    @Test fun `the label names the road the turn enters`() {
        assertEquals("Main Street", TurnLabel.road(steps(), 2))
        assertNull(TurnLabel.road(steps(road = null), 2))
    }

    @Test fun `an unnamed ramp or roundabout is named by the road it leads onto`() {
        fun leadingOn(type: ManeuverType) = listOf(
            Maneuver(type, "", rename, 334.0, 30.0),
            Maneuver(ManeuverType.MERGE, "", corner, 522.0, 40.0, road = "Main Street"),
        )
        assertEquals("Main Street", TurnLabel.road(leadingOn(ManeuverType.RAMP_RIGHT), 0))
        assertEquals("Main Street", TurnLabel.road(leadingOn(ManeuverType.ROUNDABOUT), 0))
        assertNull(TurnLabel.road(leadingOn(ManeuverType.TURN_RIGHT), 0))
    }

    @Test fun `no label after arriving`() {
        assertNull(TurnLabel.step(state(100.0).copy(arrived = true), 10.0))
    }
}
