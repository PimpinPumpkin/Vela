package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelReckonTest {
    // Davis, along W Covell Blvd.
    private val route = Route(
        polyline = listOf(LatLng(38.5615, -121.7650), LatLng(38.5615, -121.7550)),
        legs = emptyList(), distanceMeters = 870.0, durationSeconds = 80.0, durationInTrafficSeconds = null,
    )
    private val driving = MapUiState(navigating = true, activeRoute = route)
    private val fedAt = 1_000L
    private val quiet = fedAt + MapViewModel.DR_START_MS + 1

    @Test fun `a live drive on its route reckons once the feed is quiet`() {
        assertTrue(tunnelReckonEligible(driving, fedAt, quiet))
        assertFalse(tunnelReckonEligible(driving, fedAt, fedAt + 1_000L))
    }

    @Test fun `a paused drive never reckons`() {
        assertFalse(tunnelReckonEligible(driving.copy(navPaused = true), fedAt, quiet))
    }

    @Test fun `a replay, a drive off its route and no drive never reckon`() {
        assertFalse(tunnelReckonEligible(driving.copy(replaying = true), fedAt, quiet))
        assertFalse(tunnelReckonEligible(driving.copy(nav = driving.nav.copy(offRoute = true)), fedAt, quiet))
        assertFalse(tunnelReckonEligible(driving.copy(navigating = false), fedAt, quiet))
        assertFalse(tunnelReckonEligible(driving, 0L, quiet))
    }
}
