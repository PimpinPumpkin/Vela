package app.vela.core.area

import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real search replies for neighborhoods (keyless; resources/area/hood). */
class HoodTest {
    private fun first(q: String, n: String): Place =
        SearchParser.parse(q, GoogleResponse.parse(javaClass.getResource("/area/hood/$n.txt")!!.readText()), LatLng(0.0, 0.0)).places.first()

    @Test fun neighborhoodsAreAreasByGoogleType() {
        for ((q, n) in listOf(
            "Capitol Hill Seattle" to "Capitol_Hill_Seattle", "Mission District San Francisco" to "Mission_District_San_Francisco",
            "Moss Park Toronto" to "Moss_Park_Toronto", "Shoreditch London" to "Shoreditch_London", "Old North Davis" to "Old_North_Davis",
        )) {
            val p = first(q, n)
            assertEquals("$q type=${p.areaType}", AreaKind.NEIGHBORHOOD, AreaClassifier.classify(p))
            assertTrue(AreaClassifier.isArea(p))
        }
    }

    @Test fun shibuyaKeepsItsLocalityType() {
        assertEquals(AreaKind.CITY, AreaClassifier.classify(first("Shibuya Tokyo", "Shibuya_Tokyo")))
    }

    @Test fun businessDistrictTypeIsNotAnArea() {
        assertEquals(AreaKind.OTHER, AreaClassifier.classify(first("Midtown Sacramento", "Midtown_Sacramento")))
    }

    @Test fun businessLookAlikesStayBusinesses() {
        val hood = first("Capitol Hill Seattle", "Capitol_Hill_Seattle")
        val shop = hood.copy(name = "Mission District Pizza", category = "Pizza restaurant", address = "2300 Mission St, San Francisco, CA")
        val withHours = hood.copy(name = "Capitol Hill Coffee", hours = listOf("Monday: 7 AM to 5 PM"))
        val station = hood.copy(name = "Capitol Hill Station", areaType = null, category = "Light rail station", address = "140 Broadway E, Seattle, WA")
        for (p in listOf(shop, withHours, station)) assertEquals(p.name, AreaKind.OTHER, AreaClassifier.classify(p))
        assertEquals(AreaKind.NEIGHBORHOOD, AreaClassifier.classify(hood))
    }

    @Test fun neighborhoodSheetShowsOnlyWhatGoogleShows() {
        val p = first("Capitol Hill Seattle", "Capitol_Hill_Seattle").copy(editorialSummary = "Diverse Capitol Hill is packed.", address = "Seattle, WA")
        val rows = (1..12).map { MonthlyClimate(it, "M$it", 10.0, 2.0) }
        val d = AreaSheetBuilder.build(p, openMeteoClimate = ClimateTable(rows, ClimateSource.OPEN_METEO), currentMonth = 12)
        assertEquals(AreaKind.NEIGHBORHOOD, d.kind)
        assertNull(d.headerSubtitle)
        assertEquals(listOf(AreaSection.DESCRIPTION), AreaSheetPolicy.sections(d))
    }
}
