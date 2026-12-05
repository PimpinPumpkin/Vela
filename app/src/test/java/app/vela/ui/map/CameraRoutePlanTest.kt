package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TollNote
import app.vela.core.model.TravelMode
import app.vela.core.nav.CameraDetour
import app.vela.core.nav.TollCompare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraRoutePlanTest {
    private val first = route(-121.735)
    private val second = route(-121.736)
    private val state = MapUiState(directionsOpen = true, travelMode = TravelMode.DRIVE, routes = listOf(first, second))

    private val dest = LatLng(38.5449, -121.7405)
    private val savedFirst = listOf(second.copy(savedName = "Davis fixture"), first)

    @Test fun `a saved route keeps the lead under the avoid cameras setting`() {
        val plan = CameraRoutePlan()
        plan.bindAsk(dest)
        assertTrue(plan.keepsSavedLead(savedFirst, dest))
        assertFalse(plan.keepsSavedLead(listOf(first, second), dest))
        assertFalse(plan.keepsSavedLead(emptyList(), dest))
    }

    @Test fun `the camera chip lets the re-rank move a saved route on that trip only`() {
        val plan = CameraRoutePlan()
        plan.chipTapped(on = true)
        plan.bindAsk(dest)
        assertFalse(plan.keepsSavedLead(savedFirst, dest))
        // Your location as the end moves a little between counts; another trip is far away.
        assertFalse(plan.keepsSavedLead(savedFirst, LatLng(38.5455, -121.7405)))
        assertTrue(plan.keepsSavedLead(savedFirst, LatLng(38.5816, -121.4944)))
        // A later count binds nothing new.
        plan.bindAsk(LatLng(38.5816, -121.4944))
        assertTrue(plan.keepsSavedLead(savedFirst, LatLng(38.5816, -121.4944)))
    }

    @Test fun `the ask ends when the chip turns cameras off or directions close`() {
        val plan = CameraRoutePlan()
        plan.chipTapped(on = true)
        plan.bindAsk(dest)
        plan.chipTapped(on = false)
        plan.bindAsk(dest)
        assertTrue(plan.keepsSavedLead(savedFirst, dest))
        plan.chipTapped(on = true)
        plan.bindAsk(dest)
        plan.clearAsk()
        assertTrue(plan.keepsSavedLead(savedFirst, dest))
        // A tap whose count never came is dropped with the directions too.
        plan.chipTapped(on = true)
        plan.clearAsk()
        plan.bindAsk(dest)
        assertTrue(plan.keepsSavedLead(savedFirst, dest))
    }

    @Test fun `a saved route matches by identity after an asynchronous reorder`() {
        val plan = CameraRoutePlan()
        assertEquals(0, plan.indexOfRoute(second, listOf(second.copy(savedName = "Davis fixture"), first)))
        assertEquals(-1, plan.indexOfRoute(second, listOf(first)))
    }

    @Test fun `an older camera pass cannot publish after same size route replacement`() {
        val plan = CameraRoutePlan()
        val old = plan.epoch
        assertTrue(plan.isCurrent(old, TravelMode.DRIVE, state))
        plan.invalidate()
        val reordered = state.copy(routes = listOf(second, first))
        assertFalse(plan.isCurrent(old, TravelMode.DRIVE, reordered))
        assertTrue(plan.isCurrent(plan.epoch, TravelMode.DRIVE, reordered))
    }

    @Test fun `a completed side street pass cannot publish outside planning`() {
        val plan = CameraRoutePlan()
        val epoch = plan.epoch
        assertFalse(plan.isCurrent(epoch, TravelMode.DRIVE, state.copy(routes = emptyList())))
        assertFalse(plan.isCurrent(epoch, TravelMode.DRIVE, state.copy(directionsOpen = false)))
        assertFalse(plan.isCurrent(epoch, TravelMode.DRIVE, state.copy(navigating = true)))
        assertFalse(plan.isCurrent(epoch, TravelMode.DRIVE, state.copy(travelMode = TravelMode.WALK)))
    }

    @Test fun `a named route invalidates counts only if its geometry changed`() {
        val plan = CameraRoutePlan()
        val epoch = plan.epoch
        assertFalse(plan.invalidateForResnap(first, first.copy(savedName = "Davis fixture")))
        assertTrue(plan.isCurrent(epoch, TravelMode.DRIVE, state))
        assertTrue(plan.invalidateForResnap(first, second))
        assertFalse(plan.isCurrent(epoch, TravelMode.DRIVE, state))
    }

    @Test fun `a provisional route still matches its row after toll labels and an appended route`() {
        val plan = CameraRoutePlan()
        val routes = TollCompare.apply(listOf(first), TollCompare.Plan(tolledIdx = 0, avoidingIdx = null), second)
        assertEquals(TollNote.MAY_HAVE_TOLLS, routes.first().tolls)
        assertEquals(0, plan.indexOfRoute(first, routes))
        assertEquals(-1, plan.indexOfRoute(first, listOf(route(-121.735), second)))
    }

    @Test fun `a recount keeps the remaining side street request budget`() {
        val plan = CameraRoutePlan()
        assertTrue(plan.takeDetourRequest())
        assertTrue(plan.invalidateForResnap(first, second))
        repeat(CameraDetour.MAX_REQUESTS - 1) { assertTrue(plan.takeDetourRequest()) }
        assertFalse(plan.takeDetourRequest())
        plan.resetDetourBudget()
        assertEquals(CameraDetour.MAX_REQUESTS, plan.detourRequestsLeft)
    }

    private fun route(longitude: Double) = Route(
        polyline = listOf(LatLng(38.54, longitude), LatLng(38.55, longitude)),
        legs = emptyList(), distanceMeters = 1_100.0, durationSeconds = 100.0, durationInTrafficSeconds = null,
    )
}
