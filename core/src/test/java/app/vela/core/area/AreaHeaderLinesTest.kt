package app.vela.core.area

import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Test

/** The lines under an area's title and the search bar's text, from real replies (hl=en, signed out), against what Google's sheet printed. */
class AreaHeaderLinesTest {
    private val davis = LatLng(38.5449, -121.7405)
    private fun first(q: String, file: String): Place = SearchParser.parse(
        q, GoogleResponse.parse(javaClass.getResource("/area/$file.txt")!!.readText()), davis,
    ).places.first()

    private fun lines(q: String, file: String): List<String> = first(q, file).let { AreaText.headerLines(it, AreaClassifier.classify(it)) }

    @Test fun aCityShowsItsRegionAndCountry() {
        assertEquals(listOf("Metro Manila, Philippines"), lines("Manila", "headerlines/Manila"))
        assertEquals(listOf("Bolivar, Colombia"), lines("Cartagena", "headerlines/Cartagena"))
        assertEquals(listOf("National Capital District, Papua New Guinea"), lines("Port Moresby", "headerlines/Port_Moresby"))
        assertEquals(listOf("Iceland"), lines("Reykjavik", "headerlines/Reykjavik"))
        assertEquals(listOf("Sweden"), lines("Stockholm", "city/search_Stockholm"))
    }

    @Test fun aCityWithALocalScriptNameShowsItFirst() {
        assertEquals(listOf("بغداد", "Baghdad Governorate, Iraq"), lines("Baghdad", "headerlines/Baghdad"))
        assertEquals(listOf("عمّان", "Jordan"), lines("Amman", "headerlines/Amman"))
    }

    @Test fun neighborhoodsCarryTheirParentLineAndNativeName() {
        assertEquals(listOf("尖沙咀", "Kowloon, Hong Kong"), lines("Tsim Sha Tsui", "headerlines/Tsim_Sha_Tsui"))
        assertEquals(listOf("المدينة", "Marrakesh 40000, Morocco"), lines("Medina Marrakesh", "headerlines/Medina_Marrakesh"))
        assertEquals(listOf("New South Wales 2042, Australia"), lines("Newtown Sydney", "headerlines/Newtown_Sydney"))
        assertEquals(listOf("London, E2 8DA, UK"), lines("Shoreditch London", "hood/Shoreditch_London"))
    }

    @Test fun aCountryShowsOnlyItsLocalName() {
        assertEquals(listOf("Ísland"), lines("Iceland", "cityfirst/search_Iceland_davis"))
    }

    @Test fun aSuggestionRowsOneLineAddressStillGivesTheDistrictAndCountry() {
        val row = Place(id = "g:m", name = "Manila", location = LatLng(14.6, 121.0), address = "Metro Manila, Philippines")
        assertEquals("Metro Manila, Philippines", AreaText.parentLine(row, AreaKind.CITY))
    }

    @Test fun aHotelsTitleIsTheRepliesFullName() {
        assertEquals("Hotel Fasano Rio de Janeiro", first("Hotel Fasano Ipanema", "headerlines/Hotel_Fasano_Ipanema").name)
    }
}
