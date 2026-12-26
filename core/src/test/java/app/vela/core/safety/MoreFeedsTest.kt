package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder
import java.time.LocalDate

/** The feeds of [MoreFeeds] on replies saved from the real services. */
class MoreFeedsTest {
    private class Canned(private val body: String) : SafetyHttp {
        val urls = ArrayList<String>()
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
            urls += URLDecoder.decode(url, "UTF-8")
            return SafetyReply(200, this.body)
        }
    }

    private fun saved(name: String) = MoreFeedsTest::class.java.getResource("/safety/$name")!!.readText()
    private fun load(id: String, http: SafetyHttp, lat: Double, lng: Double) = runBlocking {
        MoreFeeds.sources(SafetyFetcher(http)).first { it.id == id }.load(SafetyRequest(LatLng(lat, lng), SafetyWindow(LocalDate.of(2026, 11, 30))))
    } as PointData

    @Test fun `kazakhstan's article codes become kinds of crime`() {
        val http = Canned(saved("kz_crimemap_almaty.json"))
        val d = load("kz-crimemap", http, 43.2551, 76.9450)
        val by = d.records.groupingBy { it.category }.eachCount()
        assertEquals(mapOf(SafetyCategory.VIOLENCE to 19, SafetyCategory.ROBBERY to 5, SafetyCategory.WEAPONS to 10), by)
        assertTrue(d.records.all { it.lat in 43.0..43.5 && it.lng in 76.5..77.5 })
        val asked = http.urls.first()
        assertTrue(asked, "crime_code IN ('0990'" in asked)
        // Only the date, the article and the position are asked for: never the street, the house or the case number the layer also holds.
        assertTrue(asked, "outFields=dat_sover,crime_code&" in asked)
    }

    @Test fun `an article that is not mapped is no crime of the map`() {
        assertEquals("", MoreFeeds.kazakhstan.offence(parseObject("""{"crime_code":"1050"}""")!!))
        assertEquals("robbery", MoreFeeds.kazakhstan.offence(parseObject("""{"crime_code":"1910"}""")!!))
        assertEquals("Theft From Motor Vehicle", ArcGisLayer("u", "d", listOf("T")).offence(parseObject("""{"T":"Theft From Motor Vehicle"}""")!!))
    }

    @Test fun `colorado springs reads the position out of the point column`() {
        val http = Canned(saved("colorado_springs_crimes.json"))
        val d = load("colorado-springs", http, 38.8339, -104.8214)
        assertTrue(d.records.isNotEmpty())
        assertTrue(d.records.all { it.lat in 38.7..39.0 && it.lng in -104.95..-104.7 })
        assertTrue("location_point" in http.urls.first().substringBefore("where"))
    }

    @Test fun `every feed has its profile and stands after the city that shares its box`() {
        val sources = SafetySources.default(SafetyFetcher(Canned("")))
        for (p in MoreFeeds.profiles) assertTrue(p.id, p.sourceId in sources)
        fun ids(lat: Double, lng: Double, iso: String) = SafetyProfiles.matching(LatLng(lat, lng), iso).map { it.id }
        assertEquals("dc", ids(38.9500, -77.0200, "US").first())
        assertTrue("montgomery-md" in ids(38.9847, -77.0947, "US"))
        assertEquals("mesa", ids(33.4152, -111.8315, "US").first())
        assertEquals("kazakhstan", ids(43.2551, 76.9450, "KZ").first())
        assertFalse("kazakhstan" in ids(42.8746, 74.5698, "KG")) // Bishkek lies in the same box
    }
}
