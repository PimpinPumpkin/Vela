package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/** A country's weather is its capital's, and an area's lists stay inside its country. */
class AreaConfineWeatherTest {
    private fun country(name: String, at: LatLng) = Place(id = "c:$name", name = name, location = at, areaType = "country")

    @Test fun aCountrysWeatherIsReadAtItsCapital() {
        val far = LatLng(-17.7, 0.0) // the middle of a box that wraps the date line
        for ((name, city) in listOf("Portugal" to "Lisbon", "Fiji" to "Suva", "New Zealand" to "Wellington", "Chile" to "Santiago", "South Africa" to "Pretoria")) {
            val (at, capital) = VelaCountries.capitalOf(country(name, far))!!
            assertEquals(city, capital)
            assertEquals(name, app.vela.core.safety.SafetyCountryOutlines.isoAt(at.lat, at.lng), app.vela.core.area.Continents.isoOf(name))
        }
    }

    // ---- the lists
    private val vaduz = LatLng(47.141, 9.521)
    private fun p(id: String, lat: Double, lng: Double, cat: String?) = Place(id = id, name = id, location = LatLng(lat, lng), category = cat, rating = 4.5, reviewCount = 300)

    @Test fun vaduzListsStayInLiechtensteinAndNeverHoldAParkingLot() {
        val rows = listOf(
            p("castle", 47.1394, 9.5233, "Castle"),
            p("lot", 47.1380, 9.5230, "Parking lot"),
            p("garage", 47.1400, 9.5220, "Parking garage"),
            p("buchs", 47.1650, 9.4780, "Tourist attraction"), // Switzerland, about 4 km away
            p("sargans", 47.0480, 9.4430, "Tourist attraction"), // Switzerland, about 11 km away
            p("hotel", 47.1366, 9.5224, "Hotel"),
        )
        val kept = AreaSearchWindow.confine(rows, vaduz, AreaKind.CITY).map { it.id }
        assertEquals(listOf("castle", "hotel"), kept)
    }

    @Test fun onlyParkingCategoriesAreParking() {
        assertTrue(AreaSearchWindow.isParking(p("x", 0.0, 0.0, "Parking lot")))
        assertTrue(AreaSearchWindow.isParking(p("x", 0.0, 0.0, "Parking garage")))
        assertFalse(AreaSearchWindow.isParking(p("y", 0.0, 0.0, "Park")))
        assertFalse(AreaSearchWindow.isParking(p("z", 0.0, 0.0, null)))
    }
}
