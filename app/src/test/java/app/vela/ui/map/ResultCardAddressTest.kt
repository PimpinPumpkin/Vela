package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** One address on a result card (made-up places). */
class ResultCardAddressTest {
    private val cafe = Place(id = "a", name = "Sample Cafe", location = LatLng(38.54, -121.74), category = "Cafe", address = "1 Main St, Davis, CA 95616")

    @Test fun namesakesShowTheirFullAddress() {
        assertEquals("1 Main St, Davis, CA 95616", fullAddressLine(cafe, tellApart = true))
        assertNull(fullAddressLine(cafe, tellApart = false))
    }

    @Test fun aGasStationKeepsItsStreetUnderItsHoursAlone() {
        assertNull(fullAddressLine(cafe.copy(name = "Sample Fuel", category = "Gas station"), tellApart = true))
    }
}
