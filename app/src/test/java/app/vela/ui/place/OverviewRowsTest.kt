package app.vela.ui.place

import app.vela.core.model.AboutSection
import app.vela.core.model.CustomerParking
import app.vela.core.model.PlaceRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OverviewRowsTest {
    private fun about(vararg items: String) = listOf(AboutSection("Parking", items.toList()))

    @Test fun parkingIsThePlacesOwnNotTheStreets() {
        assertEquals(CustomerParking(true), parkingOf(PlaceRows(), about("Free parking lot", "Free street parking")))
        assertEquals(CustomerParking(null), parkingOf(PlaceRows(), about("Parking Lot")))
        assertNull(parkingOf(PlaceRows(), about("Street Parking", "Wheelchair accessible parking lot")))
        assertEquals(CustomerParking(false), parkingOf(PlaceRows(parking = CustomerParking(false)), about("Free parking lot")))
    }
}
