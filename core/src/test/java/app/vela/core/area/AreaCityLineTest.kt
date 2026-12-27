package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The line under a city's name from real replies (hl=en, signed out). */
class AreaCityLineTest {
    private val davis = LatLng(38.5449, -121.7405)
    private fun search(q: String, n: String) = app.vela.core.data.google.parse.SearchParser.parse(
        q, app.vela.core.data.google.GoogleResponse.parse(javaClass.getResource("/area/city/$n.txt")!!.readText()), davis,
    ).places.first()

    @Test fun aCityWithNoRegionShowsItsCountryAsGoogleDoes() {
        val helsinki = search("Helsinki", "search_Helsinki")
        assertEquals("Finland", helsinki.address)
        assertEquals("Finland", AreaText.headerSubtitle(helsinki, AreaKind.CITY))
        assertEquals("Czechia", AreaText.headerSubtitle(search("Prague", "search_Prague"), AreaKind.CITY))
        assertEquals("Sweden", AreaText.headerSubtitle(search("Stockholm", "search_Stockholm"), AreaKind.CITY))
        assertEquals("California", AreaText.headerSubtitle(search("San Francisco", "search_San_Francisco"), AreaKind.CITY))
    }

    @Test fun twoLetterCodesAndTheUkStillReadRight() {
        val london = Place(id = "g:l", name = "London", location = LatLng(51.5, -0.12), address = "London, UK")
        assertEquals("United Kingdom", AreaText.headerSubtitle(london, AreaKind.CITY))
        val springfield = Place(id = "g:s", name = "Springfield", location = LatLng(39.8, -89.6), address = "Springfield, IL")
        assertNull("a bare code is not a country", AreaText.headerSubtitle(springfield, AreaKind.CITY))
    }
}
