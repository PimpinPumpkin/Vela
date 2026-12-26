package app.vela.core.guide

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

private fun gm(name: String): String =
    checkNotNull(GaultMillauTest::class.java.getResource("/gaultmillau/$name")) { "missing fixture $name" }.readText()

class GaultMillauTest {
    private val paris = GaultMillau.parseHits(gm("geo_paris_septime.json"))!!
    private val tokyo = GaultMillau.parseHits(gm("geo_tokyo_sugaya.json"))!!
    private val zurich = GaultMillau.parseHits(gm("geo_zurich_equitable.json"))!!

    // Paris fixture point (Septime and Clamato share it); Tokyo point of Sugaya; Zurich point of EquiTable.
    private val septime = 48.853573 to 2.38069
    private val sugaya = 35.655327476844 to 139.74249922964
    private val equitable = 47.377934 to 8.521122

    @Test fun `search page settings give the host, the key and every indexed country`() {
        val c = GaultMillau.parseConfig(gm("search_page.html"))!!
        assertEquals("https://search.gaultmillau.com", c.host)
        assertEquals("fixture-search-key-0001", c.key)
        assertEquals(19, c.countries.size)
        assertFalse("Italy is listed but not indexed", c.countries.containsKey("it"))
        assertEquals("https://fr.gaultmillau.com", c.countries["fr"])
        assertEquals("https://www.gaultmillau.ch/fr", c.countries["ch"])
        assertEquals(GaultMillau.DEFAULT_COUNTRIES, c.countries.keys)
    }

    @Test fun `a page without the blob or with a foreign search host gives no settings`() {
        assertNull(GaultMillau.parseConfig("<html><body>nothing</body></html>"))
        val evil = gm("search_page.html").replace("search.gaultmillau.com", "search.example.com")
        assertNull(GaultMillau.parseConfig(evil))
    }

    @Test fun `the geo query asks 300 m nearest first for the row's fields only`() {
        val b = GaultMillau.searchBody(48.853573, 2.38069)
        assertTrue(b.contains("\"filter\":\"_geoRadius(48.853573, 2.380690, 300)\""))
        assertTrue(b.contains("\"sort\":[\"_geoPoint(48.853573, 2.380690):asc\"]"))
        assertFalse(b.contains("peoples"))
        assertEquals("fr-restaurant-en", GaultMillau.indexFor("FR"))
    }

    @Test fun `replies parse with score toques year and distance`() {
        assertEquals(8, paris.size)
        val s = paris.first { it.slug == "septime" }
        assertEquals(14.5, s.mark!!, 1e-9)
        assertEquals(2, s.toques)
        assertEquals(2027, s.year)
        assertEquals(0.0, s.distanceM!!, 1e-9)
        assertEquals("Le Petit Baïona", paris.first { it.slug == "le-petit-baiona" }.title)
        assertNull(zurich.first().year)
        assertEquals("https://www.gaultmillau.ch/node/18750", zurich.first().externalUrl)
    }

    @Test fun `two restaurants at one point are told apart by name`() {
        assertEquals("septime", GaultMillau.pick(listOf("Septime"), septime.first, septime.second, paris)?.slug)
        assertEquals("clamato-restaurant", GaultMillau.pick(listOf("Clamato"), septime.first, septime.second, paris)?.slug)
    }

    @Test fun `a sibling venue never takes the house's award, either way round`() {
        assertEquals("septime-la-cave", GaultMillau.pick(listOf("Septime La Cave"), 48.853775, 2.380203, paris)?.slug)
        // a place named like the wine bar where the guide had only the restaurant: no match
        val onlyRestaurant = paris.filter { it.slug != "septime-la-cave" }
        assertNull(GaultMillau.pick(listOf("Septime La Cave"), 48.853775, 2.380203, onlyRestaurant))
    }

    @Test fun `accents, punctuation and restaurant words do not stop a match`() {
        assertEquals("le-petit-baiona", GaultMillau.pick(listOf("Le Petit Baiona"), septime.first, septime.second, paris)?.slug)
        assertEquals("waly-fay", GaultMillau.pick(listOf("Restaurant Waly Fay"), septime.first, septime.second, paris)?.slug)
        assertEquals("chefs-a-table", GaultMillau.pick(listOf("Chefs à Table"), septime.first, septime.second, paris)?.slug)
    }

    @Test fun `the slug names the place too`() {
        // Google's "Sushi Sugaya" against the guide's title "Sugaya" (slug sushi-sugaya)
        assertEquals("sushi-sugaya", GaultMillau.pick(listOf("Sushi Sugaya"), sugaya.first, sugaya.second, tokyo)?.slug)
        assertEquals("sushi-sugaya", GaultMillau.pick(listOf("Sugaya"), sugaya.first, sugaya.second, tokyo)?.slug)
        // the native name is tried too
        assertEquals("crony", GaultMillau.pick(listOf("クローニー", "Crony"), sugaya.first, sugaya.second, tokyo)?.slug)
    }

    @Test fun `no guess when unsure`() {
        // an unrelated name at the same point
        assertNull(GaultMillau.pick(listOf("Le Bistrot du Coin"), septime.first, septime.second, paris))
        // a bare cuisine word contains half the street
        assertNull(GaultMillau.pick(listOf("Sushi"), sugaya.first, sugaya.second, tokyo))
        // a containment farther than its cap (Vaisseau sits 149 m away; containment allows 120 m)
        assertNull(GaultMillau.pick(listOf("Vaisseau Paris 11"), septime.first, septime.second, paris))
        // two listings of one name: no pick
        val twin = paris + paris.first { it.slug == "septime" }.copy(slug = "septime-2", distanceM = 60.0)
        assertNull(GaultMillau.pick(listOf("Septime"), septime.first, septime.second, twin))
    }

    @Test fun `exact names hold across the whole radius`() {
        assertEquals("pianovins", GaultMillau.pick(listOf("Pianovins"), septime.first, septime.second, paris)?.slug)
        assertEquals("vaisseau", GaultMillau.pick(listOf("Vaisseau"), septime.first, septime.second, paris)?.slug)
    }

    @Test fun `the award carries score, toques, year and the page`() {
        val base = "https://fr.gaultmillau.com"
        val a = GaultMillau.award(paris.first { it.slug == "septime" }, base)!!
        assertEquals(14.5, a.mark, 1e-9)
        assertEquals(2, a.toques)
        assertEquals(2027, a.year)
        assertEquals("https://fr.gaultmillau.com/restaurant/septime", a.url)
        val z = GaultMillau.award(zurich.first(), "https://www.gaultmillau.ch/fr")!!
        assertEquals("https://www.gaultmillau.ch/node/18750", z.url)
        assertNull(z.year)
        assertEquals("14.5", GaultMillau.markText(14.5))
        assertEquals("17", GaultMillau.markText(17.0))
    }

    @Test fun `an unrated listing has no award and a slug on a foreign site has no page`() {
        val unrated = paris.first().copy(mark = 0.0)
        assertNull(GaultMillau.award(unrated, "https://fr.gaultmillau.com"))
        assertNull(GaultMillau.award(paris.first().copy(mark = null), "https://fr.gaultmillau.com"))
        // Benelux sites redirect /restaurant/<slug> to another restaurant: no link without the hit's own URL
        assertNull(GaultMillau.pageUrl(paris.first(), "https://www.gaultmillau.be"))
        assertNull(GaultMillau.pageUrl(paris.first().copy(slug = "node/18750"), "https://fr.gaultmillau.com"))
    }

    @Test fun `the country is the end of the address, in the app's language or in English`() {
        assertEquals("fr", GaultMillau.countryOf("80 Rue de Charonne, 75011 Paris, France", "en"))
        assertEquals("ch", GaultMillau.countryOf("Stauffacherstrasse 163, 8004 Z\u00fcrich, Schweiz", "de"))
        assertEquals("jp", GaultMillau.countryOf("1 Chome-2-3 Azabujuban, Minato City, Tokyo 106-0045, Japan", "en"))
        assertEquals("tr", GaultMillau.countryOf("Me\u015frutiyet Cd. 15, Beyo\u011flu, T\u00fcrkiye", "en"))
        assertNull(GaultMillau.countryOf("4 E 2nd St, Davis, CA 95616, United States", "en"))
        assertNull("the state is not the country", GaultMillau.countryOf("10 Peachtree St, Atlanta, Georgia, United States", "en"))
        assertNull(GaultMillau.countryOf("Georgia", "en"))
        assertNull(GaultMillau.countryOf(null, "en"))
    }

    @Test fun `only restaurants ask`() {
        assertTrue(GaultMillau.isRestaurant("French restaurant", null))
        assertTrue(GaultMillau.isRestaurant(null, "SearchResult.TYPE_RESTAURANT"))
        assertFalse(GaultMillau.isRestaurant("Supermarket", null))
        assertFalse(GaultMillau.isRestaurant("Grocery store", "SearchResult.TYPE_GROCERY_STORE"))
        assertFalse(GaultMillau.isRestaurant("Museum", null))
        assertFalse(GaultMillau.isRestaurant("Hotel", null))
    }

    // ---- client ----

    private class Fake(
        val page: () -> GuideHttpReply? = { GuideHttpReply(200, gm("search_page.html")) },
        val search: (Int, GuideHttpRequest) -> GuideHttpReply?,
    ) : GuideHttp {
        val requests = ArrayList<GuideHttpRequest>()
        var searches = 0
        override suspend fun execute(req: GuideHttpRequest): GuideHttpReply? {
            requests += req
            return if (req.jsonBody == null) page() else search(searches++, req)
        }
    }

    private class Clock(var now: Long = 1_000_000_000L) : () -> Long {
        override fun invoke() = now
    }

    @Test fun `one search per place, then the stored answer for 30 days`() = runBlocking {
        val http = Fake(search = { _, _ -> GuideHttpReply(200, gm("geo_paris_septime.json")) })
        val clock = Clock()
        val c = GaultMillauClient(http, GaultMillauStore(), clock)
        val r = c.lookup("p1", listOf("Septime"), septime.first, septime.second, "FR")
        assertEquals("match", r.outcome)
        assertEquals(2, r.requests) // page for the key, then the search
        assertEquals(14.5, r.award!!.mark, 1e-9)
        val search = http.requests.last()
        assertEquals("https://search.gaultmillau.com/indexes/fr-restaurant-en/search", search.url)
        assertEquals("Bearer fixture-search-key-0001", search.headers["Authorization"])
        // a second place reuses the key: one request
        assertEquals(1, c.lookup("p2", listOf("Clamato"), septime.first, septime.second, "FR").requests)
        // the same place again: nothing
        clock.now += 29L * 24 * 3600_000L
        val again = c.lookup("p1", listOf("Septime"), septime.first, septime.second, "FR")
        assertEquals("cached", again.outcome)
        assertEquals(0, again.requests)
        assertEquals(3, http.requests.size)
        clock.now += 2L * 24 * 3600_000L
        assertEquals("match", c.lookup("p1", listOf("Septime"), septime.first, septime.second, "FR").outcome)
    }

    @Test fun `a miss is stored, a failure is not`() = runBlocking {
        var fail = true
        val http = Fake(search = { _, _ -> if (fail) null else GuideHttpReply(200, gm("geo_paris_septime.json")) })
        val c = GaultMillauClient(http, GaultMillauStore(), Clock())
        assertEquals("failed: network", c.lookup("p1", listOf("Septime"), septime.first, septime.second, "fr").outcome)
        fail = false
        assertEquals("match", c.lookup("p1", listOf("Septime"), septime.first, septime.second, "fr").outcome)
        val miss = c.lookup("p9", listOf("Nowhere Diner"), septime.first, septime.second, "fr")
        assertTrue(miss.outcome.startsWith("no match"))
        assertEquals("cached", c.lookup("p9", listOf("Nowhere Diner"), septime.first, septime.second, "fr").outcome)
    }

    @Test fun `an uncovered country sends nothing`() = runBlocking {
        val http = Fake(search = { _, _ -> error("no search expected") })
        val c = GaultMillauClient(http, GaultMillauStore(), Clock())
        assertEquals("not covered", c.lookup("us1", listOf("Zuni Cafe"), 37.7749, -122.4194, "US").outcome)
        assertEquals("not covered", c.lookup("it1", listOf("Osteria"), 41.9, 12.5, "IT").outcome)
        assertEquals("not covered", c.lookup("x1", listOf("Somewhere"), 0.0, 0.0, null).outcome)
        assertTrue(http.requests.isEmpty())
    }

    @Test fun `a refused key is re-read once from the page`() = runBlocking {
        val http = Fake(search = { n, _ -> if (n == 0) GuideHttpReply(403, null) else GuideHttpReply(200, gm("geo_tokyo_sugaya.json")) })
        val c = GaultMillauClient(http, GaultMillauStore(), Clock())
        val r = c.lookup("t1", listOf("Sushi Sugaya"), sugaya.first, sugaya.second, "JP")
        assertEquals("match", r.outcome)
        assertEquals(4, r.requests) // page, refused search, page again, search
        assertEquals("https://jp.gaultmillau.com/restaurant/sushi-sugaya", r.award!!.url)
        assertEquals(3, r.award!!.toques)
        assertEquals(2026, r.award!!.year)
    }

    @Test fun `a rate limit pauses the source`() = runBlocking {
        val http = Fake(search = { _, _ -> GuideHttpReply(429, null) })
        val clock = Clock()
        val c = GaultMillauClient(http, GaultMillauStore(), clock)
        assertEquals("failed: 429", c.lookup("p1", listOf("Septime"), septime.first, septime.second, "FR").outcome)
        val before = http.requests.size
        assertEquals("paused", c.lookup("p2", listOf("Clamato"), septime.first, septime.second, "FR").outcome)
        assertEquals(before, http.requests.size)
        clock.now += GaultMillauClient.PAUSE_MS
        assertEquals("failed: 429", c.lookup("p2", listOf("Clamato"), septime.first, septime.second, "FR").outcome)
    }

    @Test fun `the key and answers survive a restart, and the key is re-read after 7 days`() = runBlocking {
        val dir = Files.createTempDirectory("gm").toFile()
        val f = File(dir, "gm.json")
        val clock = Clock()
        val http = Fake(search = { _, _ -> GuideHttpReply(200, gm("geo_paris_septime.json")) })
        GaultMillauClient(http, GaultMillauStore(f), clock).lookup("p1", listOf("Septime"), septime.first, septime.second, "FR")
        assertTrue(f.isFile)
        val http2 = Fake(search = { _, _ -> GuideHttpReply(200, gm("geo_paris_septime.json")) })
        val c2 = GaultMillauClient(http2, GaultMillauStore(f), clock)
        val cached = c2.lookup("p1", listOf("Septime"), septime.first, septime.second, "FR")
        assertEquals("cached", cached.outcome)
        assertNotNull(cached.award)
        assertEquals(1, c2.lookup("p2", listOf("Clamato"), septime.first, septime.second, "FR").requests)
        clock.now += GaultMillauStore.CONFIG_TTL_MS
        assertEquals(2, c2.lookup("p3", listOf("Vaisseau"), septime.first, septime.second, "FR").requests)
        dir.deleteRecursively()
        Unit
    }

    @Test fun `zurich hits carry their own page`() = runBlocking {
        val http = Fake(search = { _, _ -> GuideHttpReply(200, gm("geo_zurich_equitable.json")) })
        val r = GaultMillauClient(http, GaultMillauStore(), Clock()).lookup("z1", listOf("EquiTable"), equitable.first, equitable.second, "CH")
        assertEquals("https://www.gaultmillau.ch/node/18750", r.award!!.url)
        assertEquals(4, r.award!!.toques)
        assertNull(r.award!!.year)
    }
}
