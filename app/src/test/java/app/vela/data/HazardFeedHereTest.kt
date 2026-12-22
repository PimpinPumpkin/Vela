package app.vela.data

import app.vela.core.model.LatLng
import app.vela.ui.SimLocation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HazardFeedHereTest {

    @After fun unpin() {
        SimLocation.point.value = null
        HazardFeed.updateHere()
    }

    @Test fun `unpinning the simulated point drops it from here`() {
        val davis = LatLng(38.5449, -121.7405)
        SimLocation.point.value = davis
        assertEquals(davis, HazardFeed.updateHere())
        // No app context and no system fix in a unit test: once unpinned there is no "you" left.
        SimLocation.point.value = null
        assertNull(HazardFeed.updateHere())
    }
}
