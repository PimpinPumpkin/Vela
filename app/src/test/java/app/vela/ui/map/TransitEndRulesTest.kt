package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** London fixture, 2026-12-02: End on a started transit trip landed on the bare map; it returns to the trip's planner page. */
class TransitEndRulesTest {
    private val wimbledon = Place(id = "w", name = "Wimbledon", location = LatLng(51.4214, -0.2064))
    private val trip = TransitItinerary(durationText = "45 min")
    private val planner = MapUiState(directionsOpen = true, selected = wimbledon, travelMode = TravelMode.TRANSIT, transit = listOf(trip))

    @Test fun `start parks the planner and shows guidance`() {
        val s = planner.withTransitStarted(trip)
        assertSame(trip, s.transitNav?.itinerary)
        assertTrue(!s.directionsOpen)
        assertNull(s.selected)
        assertEquals(wimbledon, s.transitResumePlace)
    }

    @Test fun `end returns to the same trip in the planner and drops guidance`() {
        val e = planner.withTransitStarted(trip).withTransitEnded()
        assertNull(e.transitNav)
        assertTrue(e.directionsOpen)
        assertEquals(wimbledon, e.selected)
        assertEquals(TravelMode.TRANSIT, e.travelMode)
        assertSame(trip, e.transit.single())
        assertSame(trip, e.transitResumeTrip)
        assertNull(e.transitResumePlace)
    }

    @Test fun `a trip started with no planner ends on the bare map`() {
        val e = MapUiState().withTransitStarted(trip).withTransitEnded()
        assertNull(e.transitNav)
        assertNull(e.selected)
        assertTrue(!e.directionsOpen)
        assertNull(e.transitResumeTrip)
    }
}
