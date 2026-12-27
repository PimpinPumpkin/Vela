package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AreaNowParserTest {
    private fun place(name: String, type: String?) = Place(id = name, name = name, location = LatLng(38.5449, -121.7405), areaType = type)

    @Test fun aCityReadsItsOwnPointAndACountryItsCapital() {
        assertEquals(LatLng(38.5449, -121.7405) to null, AreaNowParser.pointOf(place("Davis", "locality")))
        assertEquals("Tokyo", AreaNowParser.pointOf(place("Japan", "country"))?.second)
        assertNull(AreaNowParser.pointOf(place("Europe", "continent")))
        assertNull(AreaNowParser.pointOf(place("Old North Davis", "neighborhood")))
        assertNull(AreaNowParser.pointOf(place("Davis Food Co-op", null)))
        assertTrue(AreaNowParser.url(LatLng(38.5449, -121.7405)).contains("latitude=38.54&longitude=-121.74&"))
    }

    @Test fun theReplysCurrentBlockIsRead() {
        val body = """{"latitude":38.55,"current":{"time":"2026-12-22T17:00","interval":900,"temperature_2m":9.4,"weather_code":3,"cloud_cover":88,"is_day":0}}"""
        assertEquals(AreaNow(9.4, 3, 88, false, "Tokyo"), AreaNowParser.parse(body, "Tokyo"))
        assertNull(AreaNowParser.parse("""{"error":true}""", null))
        assertNull(AreaNowParser.parse("not json", null))
    }
}
