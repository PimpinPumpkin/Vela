package app.vela.ui.map

import app.vela.core.nav.ShieldType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The drive's own road number shields pick the basemap shields' images, on the phone and the car. */
class RoadShieldsIconTest {
    @Test fun `each kind takes its image by the number's length`() {
        assertEquals("vela-shield-us-interstate_2", RoadShields.routeIcon(ShieldType.INTERSTATE, "80"))
        assertEquals("vela-shield-us-highway_2", RoadShields.routeIcon(ShieldType.US_ROUTE, "50"))
        assertEquals("vela-shield-us-state_3", RoadShields.routeIcon(ShieldType.STATE, "113"))
        assertEquals("vela-shield-road_2", RoadShields.routeIcon(ShieldType.GENERIC, "E6"))
    }

    @Test fun `the length is held to the images there are`() {
        assertEquals("vela-shield-road_6", RoadShields.routeIcon(ShieldType.GENERIC, "ABCDEFGH"))
        assertEquals("vela-shield-road_1", RoadShields.routeIcon(ShieldType.GENERIC, ""))
    }

    @Test fun `only the Interstate's number is white`() {
        assertTrue(RoadShields.lightText(ShieldType.INTERSTATE))
        assertFalse(RoadShields.lightText(ShieldType.US_ROUTE))
        assertFalse(RoadShields.lightText(ShieldType.STATE))
    }
}
