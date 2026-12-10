package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.nav.NavState
import app.vela.ui.RoadLabel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class BarRoadNameTest {
    @After fun restore() { RoadLabel.mode.value = RoadLabel.PUCK }

    @Test fun `the road name inside the bar is shortened as the pill's is`() {
        val mans = listOf(
            Maneuver(ManeuverType.DEPART, "Head west", LatLng(38.5560, -121.7500), 600.0, 60.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto West Covell Boulevard", LatLng(38.5560, -121.7570), 900.0, 80.0, road = "West Covell Boulevard"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", LatLng(38.5600, -121.7650), 0.0, 0.0),
        )
        val route = Route(mans.map { it.location }, listOf(RouteLeg(1500.0, 140.0, null, mans)), 1500.0, 140.0, null)
        val state = MapUiState(navigating = true, activeRoute = route, nav = NavState(stepIndex = 2, distanceToNextManeuver = 400.0))
        RoadLabel.mode.value = RoadLabel.IN_BAR
        assertEquals("W Covell Blvd", barRoadName(state))
    }
}
