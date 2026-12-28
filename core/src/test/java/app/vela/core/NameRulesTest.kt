package app.vela.core

import app.vela.core.data.AddressForm
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.PlaceNaming
import app.vela.core.nav.ViaRoads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NameRulesTest {
    @Test fun `the details reply's longer name replaces a name that is its first words only`() {
        assertEquals("Hotel Fasano Rio de Janeiro", PlaceNaming.fuller("Hotel Fasano", "Hotel Fasano Rio de Janeiro"))
        assertNull(PlaceNaming.fuller("Work", "Workshop Cafe"))
        assertNull(PlaceNaming.fuller("Hotel Fasano", "Hotel Fasano"))
        assertNull(PlaceNaming.fuller("Davis Commons", null))
    }

    private fun step(road: String?, meters: Double) = Maneuver(ManeuverType.TURN_LEFT, "", LatLng(38.54, -121.74), meters, 0.0, road = road)

    @Test fun `a route is named by its longest road and by a second that is a fifth of the way`() {
        assertEquals("4th Street and F Street", ViaRoads.of(listOf(step("4th Street", 300.0), step("K Street", 100.0), step("F Street", 500.0))))
        assertEquals("F Street", ViaRoads.of(listOf(step("K Street", 100.0), step("F Street", 900.0))))
        assertNull(ViaRoads.of(listOf(step(null, 100.0))))
    }

    @Test fun `an address is written as its country writes it`() {
        assertEquals("Davis, CA 95616", AddressForm.locality("us", "Davis", "California", "US-CA", "95616"))
        assertEquals("10117 Berlin", AddressForm.locality("de", "Berlin", "Berlin", "DE-BE", "10117"))
        assertEquals("Unter den Linden 77", AddressForm.street("de", "77", "Unter den Linden"))
        assertEquals("London SW1A 2AA", AddressForm.locality("gb", "London", "England", "GB-ENG", "SW1A 2AA"))
        // Without a country the line reads as before.
        assertEquals("Davis, California 95616", AddressForm.locality(null, "Davis", "California", null, "95616"))
    }
}
