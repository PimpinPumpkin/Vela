package app.vela.ui

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.nav.BackToRoute
import app.vela.core.nav.CardSteps
import app.vela.core.nav.NavState
import app.vela.ui.map.MapUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPhoneTurnTest {
    private val mans = listOf(
        Maneuver(ManeuverType.DEPART, "Head west", LatLng(38.5560, -121.7500), 600.0, 60.0),
        Maneuver(ManeuverType.TURN_LEFT, "Turn left onto W Covell Blvd", LatLng(38.5560, -121.7570), 900.0, 80.0, road = "W Covell Blvd"),
        Maneuver(ManeuverType.ARRIVE, "Arrive", LatLng(38.5600, -121.7650), 0.0, 0.0),
    )
    private val route = Route(mans.map { it.location }, listOf(RouteLeg(1500.0, 140.0, null, mans)), 1500.0, 140.0, null)

    private fun state(nav: NavState, text: String = "Turn left onto W Covell Blvd") =
        MapUiState(navigating = true, activeRoute = route, nav = nav, maneuverText = text)

    @Test fun `on the route the card shows the next turn`() {
        val t = carPhoneTurn(state(NavState(stepIndex = 1, distanceToNextManeuver = 400.0)))!!
        assertEquals(ManeuverType.TURN_LEFT, t.maneuver?.type)
        assertEquals(400.0, t.lead.meters!!, 0.0)
    }

    @Test fun `off the route the card shows no turn, as the turn card does`() {
        val rerouting = carPhoneTurn(state(NavState(stepIndex = 1, distanceToNextManeuver = 400.0, offRoute = true)))!!
        assertNull(rerouting.maneuver)
        assertEquals(CardSteps.OffLine.REROUTING, (rerouting.lead as CardSteps.Lead.Off).why)
        val noSignal = carPhoneTurn(state(NavState(stepIndex = 1, distanceToNextManeuver = 400.0, backToRoute = BackToRoute(120.0, null))))!!
        assertNull(noSignal.maneuver)
        assertEquals(CardSteps.OffLine.NO_SIGNAL, (noSignal.lead as CardSteps.Lead.Off).why)
        assertEquals("", noSignal.text)
    }

    @Test fun `away from a GPX track the card shows the way to it`() {
        val t = carPhoneTurn(state(NavState(stepIndex = 1, distanceToNextManeuver = 2_300.0, toTrackM = 60.0), "Go to the start of the route"))!!
        assertNull(t.maneuver)
        assertTrue(t.lead is CardSteps.Lead.ToTrack)
        assertEquals(60.0, t.lead.meters!!, 0.0)
        assertEquals("Go to the start of the route", t.text)
    }

    @Test fun `with the next turn waiting for a stop the card shows the stop`() {
        val waiting = state(NavState(stepIndex = 1, distanceToNextManeuver = 400.0, stopFirstM = 150.0))
        val t = carPhoneTurn(waiting, "Davis Food Co-op")!!
        assertNull(t.maneuver)
        assertEquals(CardSteps.Lead.Stop(150.0, "Davis Food Co-op", 250.0), t.lead)
        assertEquals("Davis Food Co-op", t.text)
        // With no stop named the turn shows.
        assertEquals(ManeuverType.TURN_LEFT, carPhoneTurn(waiting, null)!!.maneuver?.type)
    }

    @Test fun `outside a drive there is no card turn`() {
        assertNull(carPhoneTurn(MapUiState(), null))
    }

    @Test fun `a street in a script the app language cannot read shows its latin name`() {
        // Riyadh (google_lines/world/riyadh-1): the drive's dictionary has Google's name for the street.
        val branch = "طريق الملك فهد الفرعي"
        val turn = Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto $branch", LatLng(24.7126, 46.6730), 1800.0, 180.0, road = branch)
        val riyadh = Route(listOf(LatLng(24.7136, 46.6753), LatLng(24.7230, 46.6650)), listOf(RouteLeg(2142.0, 220.0, null, listOf(mans[0], turn, mans[2]))), 2142.0, 220.0, null)
        val s = MapUiState(
            navigating = true, activeRoute = riyadh, nav = NavState(stepIndex = 1, distanceToNextManeuver = 300.0),
            maneuverText = "Turn right onto $branch", roadNameLatin = mapOf(branch to "King Fahd Branch Rd"),
        )
        val t = carPhoneTurn(s)!!
        assertEquals("Turn right onto King Fahd Branch Rd", t.text)
        assertEquals("King Fahd Branch Rd", t.maneuver?.road)
    }
}
