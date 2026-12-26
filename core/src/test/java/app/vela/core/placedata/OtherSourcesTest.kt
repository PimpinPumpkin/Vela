package app.vela.core.placedata

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Apple's page and its token, DuckDuckGo, the switches and the pause after failures (SPEC 5.9). No request leaves the test. */
class OtherSourcesTest {
    @Before @After fun reset() {
        ProviderCircuitBreaker.reset()
        AppleMapsPlaces.clearTokenCache()
        PlaceSources.allowed = PlaceDataSource.entries.toSet()
        PlaceSources.calibration = { Calibration.DEFAULT }
    }

    private val pass = "eyJhbGciOiJFUzI1NiJ9.eyJleHAiOjE5OTk5OTk5OTl9.sig12345678901234567890"
    private val page = """
        <html><head><script id="shell-props" type="application/json">{"initialState":{"placeCache":{"1":{"component":[
          {"type":"COMPONENT_TYPE_ENTITY","valuesAvailable":1,"value":[{"entity":{"name":[{"stringValue":"Davis Food Co-op"}],"telephone":"+15307582667"}}]},
          {"type":"COMPONENT_TYPE_PLACE_INFO","valuesAvailable":1,"value":[{"placeInfo":{"center":{"lat":38.54945,"lng":-121.74},"timezone":{"identifier":"America/Los_Angeles"}}}]},
          {"type":"COMPONENT_TYPE_RATING","valuesAvailable":1,"attribution":{"vendorId":"com.yelp"},"value":[{"rating":{"ratingType":"USER_RATING","score":4.1,"maxScore":5,"numRatingsUsedForScore":305}}]}
        ]}}}}</script></head></html>
    """.trimIndent()

    /** Apple's hosts as they answer; [home] is its home page. */
    private class Apple(val page: String, val home: String?) : PlaceHttp {
        val asked = ArrayList<PlaceRequest>()
        override suspend fun fetch(req: PlaceRequest): String? {
            asked += req
            return when {
                req.url == "https://maps.apple.com/" -> home
                "/ma/bootstrap" in req.url -> """{"authInfo":{"access_token":"t1","expires_in":1800}}"""
                "/v1/search" in req.url -> """{"results":[{"id":"I1","name":"Davis Food Co-op","center":{"lat":38.54945,"lng":-121.74}}]}"""
                "place-id=I1" in req.url || "auid=42" in req.url -> page
                else -> null
            }
        }
    }

    @Test fun `the pass on Apple's own page opens its search, and the token is kept`() = runBlocking {
        val http = Apple(page, """<script data-token="$pass"></script>""")
        val (p, zone) = AppleMapsPlaces.searchSsrWithZones(http, "Davis Food Co-op", LatLng(38.5494, -121.74)).single()
        assertEquals("Davis Food Co-op", p.name)
        assertEquals("America/Los_Angeles", zone)
        assertEquals(4.1, p.rating!!.value, 1e-9)
        assertEquals("https://maps.apple.com", http.asked.first { "/ma/bootstrap" in it.url }.headers["Origin"])
        AppleMapsPlaces.searchSsrWithZones(http, "Davis Food Co-op", LatLng(38.5494, -121.74))
        assertEquals(1, http.asked.count { "/ma/bootstrap" in it.url })
    }

    @Test fun `no pass gives nothing, and Apple's id from DuckDuckGo needs none`() = runBlocking {
        val at = LatLng(38.5494, -121.74)
        val http = Apple(page, "<html></html>")
        assertTrue(AppleMapsPlaces.searchSsrWithZones(http, "Davis Food Co-op", at).isEmpty())
        val byId = Apple(page, "<html></html>")
        assertEquals("Davis Food Co-op", AppleMapsPlaces.searchSsrWithZones(byId, "Davis Food Co-op", at, appleAuidHint = "42").single().first.name)
        assertEquals(1, byId.asked.size)
    }

    @Test fun `a changed page gives nothing and never throws`() {
        assertNull(AppleMapsPlaces.parseHomeToken("<html data-token=\"short\"></html>"))
        assertTrue(AppleMapsPlaces.parsePlaceHtml("<html>please try again</html>").isEmpty())
        assertTrue(AppleMapsPlaces.parsePlaceHtml(page.take(300)).isEmpty())
        assertTrue(DuckDuckGoPlaces.parse("<html>Just a moment</html>").isEmpty())
        assertTrue(BingPlaceCard.parse("<html>One last step</html>").isEmpty())
        assertNull(AppleToken.parseBootstrap("{}"))
    }

    @Test fun `DuckDuckGo's reply reads as a place with its zone and Apple's id`() {
        val e = DuckDuckGoPlaces.parseEntries(
            """{"results":[{"name":"Burgers and Brew","address":"403 3rd St, Davis, CA 95616","coordinates":{"latitude":38.54411,"longitude":-121.74049},
            "display_phone":"+1 530-750-3600","website":"https://example.com","engine":"Yelp","rating":4,"reviews":1200,"price":2,"menu":"https://www.yelp.com/menu/x",
            "timezone":"America/Los_Angeles","image":"https://example.com/1.jpg","thumbnails":["https://example.com/2.jpg"],
            "hours":{"Mon":"11:00:00\u201323:00:00","Tue":"closed"},"amenities":{"outdoor_seating":1,"restaurant_delivery":0},
            "provider_meta":{"apple":{"place_id":"7106130646263059762"}}}]}""",
        ).single()
        assertEquals("7106130646263059762", e.appleAuid)
        assertEquals("America/Los_Angeles", e.timezone)
        assertEquals("Monday: 11 AM\u201311 PM", e.place.hours[0])
        assertEquals("Tuesday: Closed", e.place.hours[1])
        assertEquals("$$", e.place.priceText)
        assertEquals(2, e.place.photoUrls.size)
        assertEquals(true, e.place.features[AboutFeature.OUTDOOR_SEATING])
        assertEquals(false, e.place.features[AboutFeature.DELIVERY])
    }

    @Test fun `a source whose switch or remote stop is off gets no request`() = runBlocking {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val http = PlaceHttp { asked += it.url; null }
        fetchFallbackDetails(Fixtures.coop, http, 500, sources = setOf(PlaceDataSource.BING))
        assertTrue(asked.isNotEmpty() && asked.all { it.startsWith("https://www.bing.com/") })
        asked.clear()
        fetchFallbackDetails(Fixtures.coop, http, 500, sources = emptySet())
        assertTrue(asked.isEmpty())
        PlaceSources.allowed = setOf(PlaceDataSource.APPLE, PlaceDataSource.BING)
        PlaceSources.calibration = { Calibration.DEFAULT.copy(tuning = mapOf("applePlacesOff" to 1.0)) }
        assertEquals(setOf(PlaceDataSource.BING), PlaceSources.now())
    }

    @Test fun `one failure changes nothing, a second pauses for two minutes, an answer clears it`() {
        val s = ProviderCircuitBreaker.Source.BING
        ProviderCircuitBreaker.recordFailure(s, 1_000L)
        assertTrue(ProviderCircuitBreaker.canTry(s, 2_000L))
        ProviderCircuitBreaker.recordFailure(s, 2_000L)
        assertFalse(ProviderCircuitBreaker.canTry(s, 3_000L))
        assertTrue(ProviderCircuitBreaker.canTry(s, 2_000L + 2 * 60_000L))
        ProviderCircuitBreaker.recordSuccess(s)
        assertEquals(0, ProviderCircuitBreaker.failuresOf(s))
    }

    @Test fun `a pushed path must stay a path and keep its places`() {
        assertTrue(PlaceSources.usablePath(BingPlaceCard.DEFAULT_PATH, listOf("{QUERY}", "{LAT}", "{LNG}")))
        assertFalse(PlaceSources.usablePath("//evil.example/x?q={QUERY}", listOf("{QUERY}")))
        assertFalse(PlaceSources.usablePath("https://evil.example/{ID}", listOf("{ID}")))
        assertFalse(PlaceSources.usablePath("/place", listOf("{ID}")))
    }
}
