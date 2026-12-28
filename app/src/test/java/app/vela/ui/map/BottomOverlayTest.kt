package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.TravelMode
import org.junit.Assert.*
import org.junit.Test

class BottomOverlayTest {
    private val place = Place(id = "test", name = "Place", location = LatLng(38.5449, -121.7405))
    private fun overlay(state: MapUiState, search: Boolean = false, picking: Boolean = false, google: Boolean = true) =
        BottomOverlay.of(state, search, picking, google)

    @Test fun `closing a place retains a distinct outgoing frame while the target becomes empty`() {
        val open = MapUiState(selected = place)
        val outgoing = BottomOverlayFrame(open, overlay(open))
        assertEquals(BottomOverlay.NONE, overlay(open.copy(selected = null)))
        assertEquals(place, outgoing.state.selected)
        assertEquals(BottomOverlay.PLACE, outgoing.overlay)
    }

    @Test fun `async place updates and switching places do not replay entrance`() {
        assertEquals(overlay(MapUiState(selected = place)), overlay(MapUiState(selected = place.copy(id = "resolved", name = "Resolved"))))
    }

    @Test fun `directions and trip editing supersede place details`() {
        val state = MapUiState(selected = place, directionsOpen = true)
        assertEquals(BottomOverlay.DIRECTIONS, overlay(state))
        assertEquals(BottomOverlay.CLASSIC_DIRECTIONS, overlay(state, google = false))
        assertEquals(BottomOverlay.CLASSIC_DIRECTIONS, overlay(state.copy(travelMode = TravelMode.TRANSIT)))
        assertEquals(BottomOverlay.TRIP_EDITOR, overlay(state.copy(editingStops = true)))
        assertEquals(BottomOverlay.PLACE, overlay(state.copy(directionsOpen = false)))
    }

    @Test fun `the place page stays composed behind the planner for its own place only`() {
        val open = MapUiState(selected = place)
        val page = BottomOverlayFrame(open, BottomOverlay.PLACE)
        fun now(state: MapUiState) = BottomOverlayFrame(state, overlay(state))
        val planner = open.copy(directionsOpen = true)
        assertTrue(keptPlacePage.isPage(page))
        assertFalse(keptPlacePage.isPage(now(planner)))
        assertTrue(keptPlacePage.stays(page, now(planner)))
        assertTrue(keptPlacePage.stays(page, now(planner.copy(editingStops = true))))
        assertFalse(keptPlacePage.stays(page, now(open.copy(selected = null))))
        assertFalse(keptPlacePage.stays(page, now(planner.copy(selected = place.copy(id = "other")))))
        val board = BottomOverlayFrame(open.copy(stopDeparturesFor = place.id), BottomOverlay.PLACE)
        assertFalse(keptPlacePage.stays(board, now(planner)))
        val drive = now(planner.copy(navigating = true))
        assertFalse(keptPlacePage.stays(page, drive))
        assertTrue(keptPlacePage.lingerMs(drive) > 0)
        assertEquals(0L, keptPlacePage.lingerMs(now(planner)))
    }

    @Test fun `directions opened without a page compose one once the route stands`() {
        val planner = MapUiState(selected = place, directionsOpen = true)
        fun ahead(state: MapUiState) = keptPlacePage.ahead(BottomOverlayFrame(state, overlay(state)))
        assertNull(ahead(planner))
        val route = app.vela.core.model.Route(emptyList(), legs = emptyList(), distanceMeters = 1.0, durationSeconds = 1.0, durationInTrafficSeconds = null)
        val routed = planner.copy(activeRoute = route)
        val page = ahead(routed)!!
        assertEquals(BottomOverlay.PLACE, page.overlay)
        assertEquals(BottomOverlay.PLACE, overlay(page.state))
        assertNull(ahead(routed.copy(stopDeparturesFor = place.id)))
        assertNull(ahead(routed.copy(navigating = true)))
    }

    @Test fun `the offline area picker hides a sheet left open and gives it back`() {
        val state = MapUiState(selected = place, areaPicking = true)
        assertEquals(BottomOverlay.NONE, overlay(state))
        assertEquals(BottomOverlay.NONE, overlay(state.copy(directionsOpen = true)))
        assertEquals(BottomOverlay.PLACE, overlay(state.copy(areaPicking = false)))
    }

    @Test fun `search and street view hide sheets without dropping model data`() {
        val state = MapUiState(selected = place)
        assertEquals(BottomOverlay.NONE, overlay(state, search = true))
        assertEquals(BottomOverlay.NONE, overlay(state.copy(streetViewLoading = true)))
    }

    @Test fun `steps retain their own motion instead of double sliding`() {
        val state = MapUiState(selected = place, directionsOpen = true, showSteps = true)
        assertEquals(BottomOverlay.STEPS, overlay(state))
        assertFalse(overlay(state).slide)
        assertEquals(BottomOverlay.NAV_CONTROLS, overlay(MapUiState(navigating = true)))
        assertTrue(BottomOverlay.NAV_CONTROLS.slide)
        assertFalse(BottomOverlay.animateChange(BottomOverlay.STEPS, BottomOverlay.NAV_CONTROLS))
        assertFalse(BottomOverlay.animateChange(BottomOverlay.NAV_CONTROLS, BottomOverlay.STEPS))
        assertTrue(BottomOverlay.animateChange(BottomOverlay.DIRECTIONS, BottomOverlay.NAV_CONTROLS))
        assertTrue(BottomOverlay.animateChange(BottomOverlay.NAV_CONTROLS, BottomOverlay.NONE))
    }

    @Test fun `a place opened while drawing takes the slot and the drawing keeps its typed name`() {
        val drawing = MapUiState(drawing = DrawState(name = "Fence line"))
        assertEquals(BottomOverlay.SHAPES, overlay(drawing))
        // The drawing bar leaves composition here, so the name cannot live in the bar.
        val withPlace = drawing.copy(selected = place)
        assertEquals(BottomOverlay.PLACE, overlay(withPlace))
        assertEquals("Fence line", withPlace.drawing?.name)
        assertEquals(BottomOverlay.SHAPES, overlay(withPlace.copy(selected = null)))
    }

    @Test fun `results return after place closes and remain available in pick mode`() {
        val state = MapUiState(results = listOf(place), selected = place)
        assertEquals(BottomOverlay.PLACE, overlay(state))
        val results = state.copy(selected = null)
        assertEquals(BottomOverlay.RESULTS, overlay(results))
        assertEquals(BottomOverlay.NONE, overlay(results, search = true))
        assertEquals(BottomOverlay.RESULTS, overlay(results, search = true, picking = true))
    }

    @Test fun `a live drive never shows the route chooser, even under leftover results`() {
        val leftover = MapUiState(navigating = true, directionsOpen = true, selected = place, results = listOf(place))
        assertEquals(BottomOverlay.PLACE, overlay(leftover))
        assertEquals(BottomOverlay.PLACE, overlay(leftover, google = false))
        assertEquals(BottomOverlay.NAV_CONTROLS, overlay(leftover.copy(results = emptyList())))
    }

    @Test fun `a resume gives way to a trip planned while it waited`() {
        val tap = MapUiState(query = "coffee", results = listOf(place))
        assertFalse(ResumeYield.movedOn(tap, tap))
        assertTrue(ResumeYield.movedOn(tap, tap.copy(selected = place)))
        assertTrue(ResumeYield.movedOn(tap, tap.copy(directionsOpen = true)))
        assertTrue(ResumeYield.movedOn(tap, tap.copy(query = "gas")))
        assertTrue(ResumeYield.movedOn(tap, tap.copy(navigating = true)))
        // Clearing the search or closing what was open is not a new plan.
        assertFalse(ResumeYield.movedOn(tap, tap.copy(query = "", results = emptyList())))
    }
}
