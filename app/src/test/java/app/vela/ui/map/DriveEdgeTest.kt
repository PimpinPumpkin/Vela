package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveEdgeTest {
    // A simulated drive or a replay ended with the map panned into the overview.
    private val leftLoose = MapUiState(navCameraDetached = true, inNavOverview = true)

    @Test fun `a drive starts with the camera following the car`() {
        val started = leftLoose.acrossDriveEdge(started = true)
        assertFalse(started.navCameraDetached)
        assertFalse(started.inNavOverview)
    }

    @Test fun `a drive under way keeps a pan`() {
        val panned = MapUiState(navigating = true, navCameraDetached = true)
        assertTrue(panned.acrossDriveEdge(started = false).navCameraDetached)
        assertEquals(panned, panned.acrossDriveEdge(started = false))
    }
}
