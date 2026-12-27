package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Apple's suggestions, on made-up replies. */
class AppleSuggestTest {
    private val near = LatLng(38.5449, -121.7405)
    private val pass = "a".repeat(30) + "." + "b".repeat(30) + "." + "c".repeat(30)

    private val reply = """{"results":[
        {"type":"BUSINESS","displayLines":["Alder Cafe","12 First St, Davis"],"location":{"lat":38.5449,"lng":-121.7405},"muid":"1","poiCategory":"Cafe"},
        {"type":"ADDRESS","displayLines":["Alder Way","Davis, CA"],"location":{"lat":38.5500,"lng":-121.7400},"id":"2"},
        {"type":"QUERY","displayLines":["alder"]},
        {"type":"BUSINESS","displayLines":["No position"]},
        {"type":"OTHER","displayLines":["x"],"location":{"lat":1,"lng":1}}]}"""

    private inner class Site(var status: Int = 200) : AppleSuggest.Http {
        val asked = ArrayList<Pair<String, Map<String, String>>>()
        override suspend fun get(url: String, headers: Map<String, String>): AppleSuggest.Reply {
            asked += url to headers
            if (status != 200) return AppleSuggest.Reply(status, null)
            return AppleSuggest.Reply(
                200,
                when {
                    "searchAutocomplete" in url -> reply
                    "bootstrap" in url -> """{"authInfo":{"access_token":"made-up","expires_in":1800}}"""
                    else -> """<div data-token="$pass"></div>"""
                },
            )
        }
    }

    @Test fun readsPlacesKindsAndQueries() {
        val a = AppleSuggest.parse(reply)!!
        assertEquals(listOf("apple:1", "apple:2"), a.places.map { it.id })
        assertEquals("12 First St, Davis", a.places[0].address)
        assertEquals(mapOf("apple:1" to "Coffee shop"), a.kinds)
        assertEquals(listOf("alder"), a.queries)
        assertNull(AppleSuggest.parse("<html>"))
    }

    @Test fun asksWithItsOwnNameAndNoOrigin() = runBlocking {
        val site = Site()
        val apple = AppleSuggest(site)
        assertEquals(2, apple.suggest("alde", near, "en-US")!!.places.size)
        apple.suggest("alder", near, "en-US")
        // the page and the token once, then one request per text
        assertEquals(4, site.asked.size)
        assertTrue(site.asked.all { (_, h) -> h.getValue("User-Agent").startsWith("Vela") && "Origin" !in h && "Referer" !in h })
        assertEquals("Bearer $pass", site.asked[1].second["Authorization"])
        assertEquals("Bearer made-up", site.asked[2].second["Authorization"])
        assertTrue(site.asked[2].first.contains("q=alde&searchLocation=38.54490,-121.74050&lang=en-US"))
    }

    @Test fun twoLettersAskNothing() = runBlocking {
        val site = Site()
        assertNull(AppleSuggest(site).suggest("al", near, "en"))
        assertTrue(site.asked.isEmpty())
    }

    @Test fun aRefusalIsFinalForHours() = runBlocking {
        var now = 0L
        val site = Site(403)
        val apple = AppleSuggest(site) { now }
        assertNull(apple.suggest("alder", near, "en"))
        site.status = 200
        now = AppleSuggest.REFUSED_MS - 1
        assertNull(apple.suggest("alder", near, "en"))
        assertEquals(1, site.asked.size)
        now = AppleSuggest.REFUSED_MS + 1
        assertEquals(2, apple.suggest("alder", near, "en")!!.places.size)
    }

    @Test fun shownRowsStayAndTakeTheirTwinsKind() {
        val google = Place(id = "g1", name = "Alder Cafe", location = LatLng(38.5450, -121.7405), address = "12 First Street")
        val (rows, kinds) = AppleSuggest.merge(listOf(google), AppleSuggest.parse(reply)!!)
        assertEquals(listOf("g1", "apple:2"), rows.map { it.id })
        assertEquals(mapOf("g1" to "Coffee shop"), kinds)
        assertEquals("Coffee shop \u00b7 12 First Street", AppleSuggest.subtitle(kinds["g1"], google.address))
        assertEquals("12 First Street", AppleSuggest.subtitle(null, google.address))
        assertNull(AppleSuggest.subtitle(null, null))
    }

    @Test fun aLongerNameAtTheSameSpotIsTheSameBusiness() {
        val shown = Place(id = "g", name = "Alder", location = near)
        val longer = Place(id = "apple:l", name = "Alder Coffee Company", location = LatLng(38.5450, -121.7405))
        assertTrue(AppleSuggest.samePlace(shown, longer, "Coffee shop"))
        // another name, a town row, or the same words a street away
        assertTrue(!AppleSuggest.samePlace(shown, longer.copy(name = "Aldergate Coffee"), "Coffee shop"))
        assertTrue(!AppleSuggest.samePlace(shown, longer, null))
        assertTrue(!AppleSuggest.samePlace(shown, longer.copy(location = LatLng(38.5480, -121.7405)), "Coffee shop"))
    }

    @Test fun aTownIsOnePlaceAcrossItsSpanAndAShopIsNot() {
        val town = Place(id = "g", name = "Davis", location = near)
        val far = Place(id = "apple:t", name = "Davis", location = LatLng(38.60, -121.7405))
        assertTrue(AppleSuggest.samePlace(town, far, null))
        assertTrue(!AppleSuggest.samePlace(town, far, "Bakery"))
    }
}
