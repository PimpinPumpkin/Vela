package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.nav.CardSteps
import app.vela.core.nav.NavState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackCardTest {
    // A GPX track in Davis whose first turn is 2.3 km along it.
    private val steps = listOf(
        Maneuver(ManeuverType.DEPART, "Head north", LatLng(38.5449, -121.7405), 2_300.0, 400.0),
        Maneuver(ManeuverType.TURN_LEFT, "Turn left onto W Covell Blvd", LatLng(38.5615, -121.7405), 900.0, 120.0),
        Maneuver(ManeuverType.ARRIVE, "Arrive", LatLng(38.5615, -121.7510), 0.0, 0.0),
    )

    private fun shown(nav: NavState, text: String) = ManeuverMapper.shownStep(CardSteps.lead(nav, null), nav.stepIndex, steps, text)

    @Test fun `away from the track the car shows the way to it at its distance`() {
        val (m, meters) = shown(NavState(stepIndex = 1, distanceToNextManeuver = 2_300.0, toTrackM = 60.0), "Go to the start of the route")!!
        assertEquals(ManeuverType.DEPART, m.type)
        assertEquals("Go to the start of the route", m.instruction)
        assertEquals(60.0, meters, 0.0)
    }

    @Test fun `on the track the car shows the next step`() {
        val (m, meters) = shown(NavState(stepIndex = 1, distanceToNextManeuver = 700.0), "")!!
        assertEquals(ManeuverType.TURN_LEFT, m.type)
        assertEquals(700.0, meters, 0.0)
    }

    @Test fun `off the route the car shows no step`() {
        assertNull(shown(NavState(stepIndex = 1, offRoute = true), ""))
    }
}
