package app.vela.core.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The step list's Drive options choices for one drive (issue #1121, SPEC 4.4 Drive options):
 *  the drive's own choice wins over the saved toggle and ends with the drive. */
class DriveAvoidTripTest {
    @After fun reset() {
        RoutingPrefs.avoidTolls = false
        RoutingPrefs.avoidHighways = false
        RoutingPrefs.avoidFerries = false
        RoutingPrefs.clearTrip()
    }

    @Test fun `with no choice of its own the drive follows the saved toggles`() {
        RoutingPrefs.avoidTolls = true
        RoutingPrefs.avoidHighways = true
        assertTrue(RoutingPrefs.avoidTollsNow)
        assertTrue(RoutingPrefs.avoidHighwaysNow)
        assertFalse(RoutingPrefs.avoidFerriesNow)
    }

    @Test fun `the drive's own choice wins either way`() {
        RoutingPrefs.avoidHighways = true
        RoutingPrefs.tripHighways = false
        assertFalse(RoutingPrefs.avoidHighwaysNow)
        RoutingPrefs.tripFerries = true
        assertTrue(RoutingPrefs.avoidFerriesNow)
        // Off for this drive beats "Avoid tolls this trip" from the toll warning too.
        RoutingPrefs.tripAvoidTolls = true
        RoutingPrefs.tripTolls = false
        assertFalse(RoutingPrefs.avoidTollsNow)
        RoutingPrefs.tripTolls = null
        assertTrue(RoutingPrefs.avoidTollsNow)
    }

    @Test fun `the drive's choices end with it`() {
        RoutingPrefs.avoidFerries = true
        RoutingPrefs.tripAvoidTolls = true
        RoutingPrefs.tripTolls = true
        RoutingPrefs.tripHighways = true
        RoutingPrefs.tripFerries = false
        RoutingPrefs.tripCameras = true
        RoutingPrefs.clearTrip()
        assertFalse(RoutingPrefs.tripAvoidTolls)
        assertNull(RoutingPrefs.tripTolls)
        assertNull(RoutingPrefs.tripHighways)
        assertNull(RoutingPrefs.tripFerries)
        assertNull(RoutingPrefs.tripCameras)
        assertFalse(RoutingPrefs.avoidTollsNow)
        assertEquals(true, RoutingPrefs.avoidFerriesNow)
    }
}
