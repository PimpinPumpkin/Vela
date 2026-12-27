package app.vela.core.area

import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Test

/** The real open path of a city typed in the search box: the search reply's first place, before any details reply. */
class SeoulOpenPathTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val seoul = SearchParser.parse(
        "Seoul", GoogleResponse.parse(javaClass.getResource("/area/wrongentity/search_Seoul_davis.txt")!!.readText()), davis,
    ).places.first()

    @Test fun theSearchReplyCarriesTheCityTypeAndTheCountryLine() {
        assertEquals("Seoul", seoul.name)
        assertEquals("type=${seoul.areaType} cat=${seoul.category} addr=${seoul.address} parent=${seoul.parentLine}", AreaKind.REGION, AreaClassifier.classify(seoul))
        assertEquals("South Korea", AreaText.parentLine(seoul, AreaKind.REGION))
        assertEquals(listOf("서울특별시", "South Korea"), AreaText.headerLines(seoul, AreaKind.REGION))
    }

    @Test fun theShortAdministrativeAreaTokenIsARegion() {
        assertEquals("administrative_area1", AreaClassifier.decodePlaceType("CgVTZW91bJIBFGFkbWluaXN0cmF0aXZlX2FyZWEx4AEA"))
        assertEquals(AreaKind.REGION, AreaClassifier.classify("administrative_area1", null))
        assertEquals(AreaKind.REGION, AreaClassifier.classify("administrative_area2", null))
    }
}
