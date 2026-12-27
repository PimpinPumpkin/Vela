package app.vela.ui.nav

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Test

class ArrivalSpotTest {
    @Test fun degreesMinutesAndSeconds() {
        assertEquals("38°33'10.8\"N 121°44'24.0\"W", formatSpot(LatLng(38.553, -121.74)))
    }

    @Test fun aRoundedSixtyCarries() {
        assertEquals("39°00'00.0\"S 0°00'00.0\"E", formatSpot(LatLng(-38.9999999, 0.0)))
    }
}
