package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

/** What the chip over the arrow says while a drive has no fix it can steer by. */
class GpsLostTest {
    @Test fun `the grant comes before the switch, and a wait only when both are there`() {
        assertEquals(GpsLost.APPROXIMATE, GpsLost.why(precise = false, gpsOn = true))
        assertEquals(GpsLost.APPROXIMATE, GpsLost.why(precise = false, gpsOn = false))
        assertEquals(GpsLost.OFF, GpsLost.why(precise = true, gpsOn = false))
        assertEquals(GpsLost.SEARCHING, GpsLost.why(precise = true, gpsOn = true))
    }
}
