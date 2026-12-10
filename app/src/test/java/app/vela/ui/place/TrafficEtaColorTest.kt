package app.vela.ui.place

import androidx.car.app.model.CarColor
import androidx.compose.ui.graphics.Color
import app.vela.car.ManeuverMapper
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TrafficGrade
import app.vela.ui.SheetPalette
import app.vela.ui.map.MapUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Every time colored by traffic takes the route's one grade (`Route.trafficGrade`, SPEC 4.2): the
 * route list's times and words, the drive bar's time left and the car's. A 3 minute town trip
 * 40 s slow is green on all of them.
 */
class TrafficEtaColorTest {
    private fun route(typicalS: Double, liveS: Double?) =
        Route(listOf(LatLng(38.5449, -121.7405), LatLng(38.5560, -121.7405)), emptyList(), 1200.0, typicalS, liveS)

    private val town = route(190.0, 230.0)       // x1.21, 40 s
    private val slow = route(1800.0, 2200.0)     // x1.22, 400 s
    private val jammed = route(1800.0, 2700.0)   // x1.5, 900 s
    private val none = route(1800.0, null)

    @Test fun `the route list colors by the grade`() {
        assertEquals(Color(0xFF6ED58B), trafficEtaColor(town))
        assertEquals(SheetPalette.TrafficAmber, trafficEtaColor(slow))
        assertEquals(SheetPalette.TrafficRed, trafficEtaColor(jammed))
        assertNull(trafficEtaColor(none))
    }

    @Test fun `the car colors by the grade`() {
        assertEquals(CarColor.GREEN, ManeuverMapper.trafficColor(town.trafficGrade))
        assertEquals(CarColor.YELLOW, ManeuverMapper.trafficColor(slow.trafficGrade))
        assertEquals(CarColor.RED, ManeuverMapper.trafficColor(jammed.trafficGrade))
        assertNull(ManeuverMapper.trafficColor(none.trafficGrade))
    }

    @Test fun `the drive bar takes the grade, and none while the traffic is stale`() {
        assertEquals(TrafficGrade.LIGHT, MapUiState(activeRoute = town).etaTraffic)
        // The bar grades the road still ahead: the jam must be ahead of the car to count.
        val jamAhead = jammed.copy(trafficSpans = listOf(app.vela.core.model.TrafficSpan(3, 0.0, 1000.0)))
        val start = app.vela.core.nav.NavState(remainingDistance = 1200.0)
        assertEquals(TrafficGrade.HEAVY, MapUiState(activeRoute = jamAhead, nav = start).etaTraffic)
        assertEquals(TrafficGrade.LIGHT, MapUiState(activeRoute = jammed, nav = start).etaTraffic)
        assertNull(MapUiState(activeRoute = jamAhead, nav = start, trafficStale = true).etaTraffic)
        assertNull(MapUiState(activeRoute = none).etaTraffic)
    }
}
