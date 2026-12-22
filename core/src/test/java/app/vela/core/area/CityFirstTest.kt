package app.vela.core.area

import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Search replies asked near Davis, California: the city, the province and the station a name stands for. */
class CityFirstTest {
    private val davis = LatLng(38.5449, -121.7405)
    private fun raw(n: String) = javaClass.getResource("/area/cityfirst/$n.txt")!!.readText()
    private fun search(q: String, n: String) = SearchParser.parse(q, GoogleResponse.parse(raw(n)), davis).places
    private fun stand(id: String, name: String, address: String?, lat: Double, lng: Double, category: String? = null) =
        Place(id = id, name = name, location = LatLng(lat, lng), address = address, category = category)

    // ---- the real search replies
    @Test fun londonSearchRowIsTheCityAndLeadsAboveABusiness() {
        val city = search("London", "search_London_davis").first()
        assertEquals(AreaKind.CITY, AreaClassifier.classify(city))
        val restaurant = stand("g:r", "London Fish & Chips", "1 High St, London, UK", 51.5, -0.12, "Restaurant")
        assertEquals(city.id, AreaClassifier.areaFirst("London", listOf(restaurant, city))[0].id)
        assertEquals(restaurant.id, AreaClassifier.areaFirst("London restaurants", listOf(restaurant, city))[0].id)
    }

    @Test fun provincesAndPrefecturesAreRegions() {
        assertEquals(AreaKind.REGION, AreaClassifier.classify(search("Tokyo", "search_Tokyo_davis").first()))
        assertEquals(AreaKind.REGION, AreaClassifier.classify(search("Ontario", "search_Ontario_davis").first()))
    }

    @Test fun antarcticResearchStationIsNotAnArea() {
        val station = search("Davis Station", "search_Davis_Station_antarctica").first()
        assertEquals("locality", station.areaType) // Google's own type for it
        assertFalse(AreaClassifier.isArea(station))
        assertFalse(AreaSuggest.isCityRow(station))
    }
}
