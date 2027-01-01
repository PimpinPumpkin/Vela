package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveEdgeTest {
    // A simulated drive or a replay ended with the map panned into the overview.
    private val leftLoose = MapUiState(navCameraDetached = true, inNavOverview = true)
    private val cafe = Place(id = "cafe", name = "Cafe", location = LatLng(38.5449, -121.7405))

    @Test fun `a drive starts with the camera following the car`() {
        val started = leftLoose.acrossDriveEdge(started = true, ended = false)
        assertFalse(started.navCameraDetached)
        assertFalse(started.inNavOverview)
    }

    @Test fun `a drive under way keeps a pan and its stop offer`() {
        val panned = MapUiState(navigating = true, navCameraDetached = true, navTapCandidate = cafe, navTapDetourMin = 4)
        assertTrue(panned.acrossDriveEdge(started = false, ended = false).navCameraDetached)
        assertEquals(panned, panned.acrossDriveEdge(started = false, ended = false))
    }

    @Test fun `a stop offered while driving ends with the drive`() {
        val offered = MapUiState(navigating = true, navTapCandidate = cafe, navTapDetourMin = 4)
        val ended = offered.acrossDriveEdge(started = false, ended = true)
        assertNull(ended.navTapCandidate)
        assertNull(ended.navTapDetourMin)
        // One the end left behind does not open the next drive.
        val next = offered.copy(navigating = false).acrossDriveEdge(started = true, ended = false)
        assertNull(next.navTapCandidate)
    }

    @Test fun `a stop search goes with its drive`() {
        val searching = MapUiState(navigating = true, stopFinder = StopFinder(query = "Gas station"))
        assertNull(searching.acrossDriveEdge(started = false, ended = true).stopFinder)
        assertNull(searching.acrossDriveEdge(started = true, ended = false).stopFinder)
        assertEquals(searching, searching.acrossDriveEdge(started = false, ended = false))
    }
}
