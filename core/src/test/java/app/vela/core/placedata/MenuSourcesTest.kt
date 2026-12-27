package app.vela.core.placedata

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Menus outside Google (Wolt, a restaurant's own menu link). The fixtures are a few entries of Wolt's feed for Oslo and for
 * Prague, one restaurant's menu, and the links of three restaurant pages; nothing here touches the network.
 */
class MenuSourcesTest {
    private fun text(name: String) = checkNotNull(javaClass.getResource("/placedata/$name")) { "missing fixture $name" }.readText()
    private val venues = WoltMenu.parseFeed(text("wolt_feed_oslo.json"))
    private val honsanAt = LatLng(59.9129731, 10.7374328)

    @Test fun `the feed gives every venue with slug position and currency`() {
        assertEquals(4, venues.size)
        val h = venues.first { it.slug == "honsan-oslo" }
        assertEquals("Honsan", h.name)
        assertEquals("NOK", h.currency)
        assertEquals(59.9129731, h.location.lat, 1e-6)
        assertEquals(10.7374328, h.location.lng, 1e-6)
    }

    @Test fun `a changed or empty feed gives nothing instead of throwing`() {
        assertEquals(emptyList<WoltMenu.Venue>(), WoltMenu.parseFeed("not json"))
        assertEquals(emptyList<WoltMenu.Venue>(), WoltMenu.parseFeed("""{"sections":[{"items":[{"venue":{"name":"x"}}]}]}"""))
        assertEquals(emptyList<app.vela.core.model.MenuSection>(), WoltMenu.parseAssortment("[]", "NOK"))
    }

    @Test fun `the venue is the place when the name matches and it stands close`() {
        assertEquals("honsan-oslo", WoltMenu.pick("Honsan Restaurant", honsanAt, venues)?.slug)
        // "Dinner Restaurant" is Wolt's "Dinner Nationaltheatret" 8 m away
        assertEquals("dinner", WoltMenu.pick("Dinner Restaurant", LatLng(59.9138, 10.7348), venues)?.slug)
    }

    @Test fun `a nearby venue with another name is not the place`() {
        // Egon stands 150 m from where Sumo is looked for; sharing "Karl Johan" in the street name is no match
        assertNull(WoltMenu.pick("Sumo Restaurant Karl Johans Gate", LatLng(59.9141, 10.7379), venues))
    }

    @Test fun `the right name a kilometer away is not the place`() {
        assertNull(WoltMenu.pick("Honsan Restaurant", LatLng(59.9229, 10.7374), venues))
    }

    @Test fun `names are compared without filler words`() {
        assertTrue(MenuSources.sameName("LA-Moon AS", "La Moon"))
        assertTrue(MenuSources.sameName("Honsan Restaurant", "Honsan"))
        assertTrue(MenuSources.sameName("Jaipur Indian Restaurant", "Jaipur"))
        assertFalse(MenuSources.sameName("Sumo Restaurant Karl Johans Gate", "Egon Karl Johan"))
        assertFalse(MenuSources.sameName("Roots Restaurant", "Kos Kos"))
    }

    @Test fun `the assortment gives sections with prices, drops nameless items and empty categories, and lifts a subcategory`() {
        val s = WoltMenu.parseAssortment(text("wolt_assortment_honsan.json"), "NOK", Locale.US)
        assertEquals(listOf("Dim Sum & Forretter", "Husets anbefalinger", "Wine"), s.map { it.title })
        assertEquals(listOf("D3. Siu Mai", "D4. Wonton", "D5. Har Gow"), s[0].items.map { it.name })
        assertEquals("NOK 115", s[0].items[0].price)
        assertEquals("3 stk. Dampet dumpling med svin, reke og sweet chili saus", s[0].items[0].description)
        assertEquals("NOK 385", s[1].items[1].price)
        assertEquals(listOf("D3. Siu Mai"), s[2].items.map { it.name })
    }

    @Test fun `prices follow the currency's own decimals`() {
        assertEquals("NOK 290", WoltMenu.price(29000.0, "NOK", Locale.US))
        assertEquals("$120.50", WoltMenu.price(12050.0, "USD", Locale.US))
        assertEquals("¥1500", WoltMenu.price(1500.0, "JPY", Locale.US))
        assertEquals("1.50", WoltMenu.price(150.0, "ZZZ", Locale.US).removePrefix("ZZZ "))
    }

    @Test fun `a restaurant's menu page is the exact meny page before seasonal ones and PDFs`() {
        assertEquals("https://www.restaurantro.no/meny", SiteMenu.find("https://www.restaurantro.no/", text("site_home_ro.html")))
        assertEquals(
            "http://honsan.no/meny-hos-honsan-dim-sum-stir-fry-kinesisk-mat-oslo/",
            SiteMenu.find("http://honsan.no", text("site_home_honsan.html")),
        )
    }

    @Test fun `a menu section on the home page itself is the link`() {
        assertEquals("http://www.cotto.no/#meny", SiteMenu.find("http://www.cotto.no/", text("site_home_cotto.html")))
    }

    @Test fun `a page with no menu link gives none`() {
        assertNull(SiteMenu.find("https://www.pizzavivaitalia.no/", text("site_home_nomenu.html")))
    }

    @Test fun `a website that is itself a menu page is the link, and seasonal or daily menus alone are none`() {
        assertEquals("https://x.example/rade-hentemeny", SiteMenu.find("https://x.example/rade-hentemeny", """<a href="/fredrikstad-hentemeny">Fredrikstad</a>"""))
        assertNull(SiteMenu.find("https://x.example/", """<a href="/julemeny-2026">Julemeny</a><a href="/stortingsgata/daily-menu/">Daily menu</a>"""))
    }

    @Test fun `a PDF is the link when the page has no menu page`() {
        val html = """<a href="/files/Spisekart-2026.pdf">Last ned</a><a href="/om-oss">Om oss</a>"""
        assertEquals("https://x.example/files/Spisekart-2026.pdf", SiteMenu.find("https://x.example/", html))
    }

    @Test fun `the same feed and menu shape works in Prague, and a city Wolt does not serve gives no venue`() {
        val prague = WoltMenu.parseFeed(text("wolt_feed_prague.json"))
        assertEquals(3, prague.size)
        assertEquals("CZK", prague[0].currency)
        assertEquals("vinohradsky-parlament", WoltMenu.pick("Vinohradský Parlament Restaurant", LatLng(50.0754063, 14.4383589), prague)?.slug)
        assertEquals("bruxx", WoltMenu.pick("Bruxx", LatLng(50.0756294, 14.4379472), prague)?.slug)
        val s = WoltMenu.parseAssortment(text("wolt_assortment_prague.json"), "CZK", Locale.US)
        assertEquals("🍴 MENŠÍ JÍDLA", s.single().title)
        assertEquals("CZK 199", s.single().items[0].price)
        assertEquals(emptyList<WoltMenu.Venue>(), WoltMenu.parseFeed(text("wolt_feed_tokyo_none.json")))
    }

    private class Fake(val replies: Map<String, String?>) : MenuHttp {
        val asked = ArrayList<String>()
        override suspend fun get(url: String): String? {
            asked += url
            return replies.entries.firstOrNull { url.contains(it.key) }?.value
        }
    }

    private val wolt = mapOf(
        "pages/restaurants" to text("wolt_feed_oslo.json"),
        "honsan-oslo/assortment" to text("wolt_assortment_honsan.json"),
    )

    @Test fun `Wolt's menu is found once and kept`() = runBlocking {
        val http = Fake(wolt)
        val src = MenuSources(http)
        val e = src.lookup("Honsan Restaurant", honsanAt, "http://honsan.no")
        assertEquals("Wolt", e.provider)
        assertEquals(3, e.sections.size)
        assertTrue(e.hasMenu)
        assertEquals(2, http.asked.size)
        assertEquals(e, src.lookup("Honsan Restaurant", honsanAt, "http://honsan.no"))
        assertEquals(2, src.requests)
        assertEquals(2, http.asked.size)
    }

    @Test fun `a list row asks the area feed only, never a menu or a website`() = runBlocking {
        val http = Fake(wolt + ("honsan.no" to text("site_home_honsan.html")))
        val src = MenuSources(http)
        assertEquals("honsan-oslo", src.areaVenue("Honsan Restaurant", honsanAt)?.slug)
        assertNull(src.areaVenue("Sumo Restaurant Karl Johans Gate", LatLng(59.9141, 10.7379)))
        assertEquals(1, http.asked.size)
        assertTrue(http.asked.single().contains("pages/restaurants"))
    }

    @Test fun `a city with no Wolt gives no venue and the empty answer is kept`() = runBlocking {
        val http = Fake(mapOf("pages/restaurants" to text("wolt_feed_tokyo_none.json")))
        val src = MenuSources(http)
        assertNull(src.areaVenue("Anything", LatLng(35.6812, 139.7671)))
        assertNull(src.areaVenue("Else", LatLng(35.6812, 139.7671)))
        assertEquals(1, src.requests)
    }

    @Test fun `an area feed is kept for 12 hours and asked again after`() = runBlocking {
        var t = 0L
        val http = Fake(wolt)
        val src = MenuSources(http) { t }
        src.areaVenue("Honsan Restaurant", honsanAt)
        t += 11L * 60 * 60 * 1000
        src.areaVenue("Honsan Restaurant", honsanAt)
        assertEquals(1, http.asked.size)
        t += 2L * 60 * 60 * 1000
        src.areaVenue("Honsan Restaurant", honsanAt)
        assertEquals(2, http.asked.size)
    }

    @Test fun `without Wolt the feed is not asked`() = runBlocking {
        val http = Fake(wolt)
        MenuSources(http).lookup("Honsan Restaurant", honsanAt, null, useWolt = false)
        assertTrue(http.asked.isEmpty())
    }

    @Test fun `the feed is asked once for places in the same cell`() = runBlocking {
        val http = Fake(wolt + ("ricksha-pakistani-street-food/assortment" to null))
        val src = MenuSources(http)
        src.lookup("Honsan Restaurant", honsanAt, null)
        src.lookup("Ricksha Pakistani Street Food", LatLng(59.912668, 10.735821), null)
        assertEquals(1, http.asked.count { it.contains("pages/restaurants") })
    }

    @Test fun `the website is read for a menu link when nothing else has one`() = runBlocking {
        val http = Fake(wolt + ("restaurantro.no" to text("site_home_ro.html")))
        val e = MenuSources(http).lookup("Restaurant Ro", LatLng(59.4187, 10.6773), "https://www.restaurantro.no/")
        assertEquals("https://www.restaurantro.no/meny", e.link)
        assertNull(e.provider)
    }

    @Test fun `Facebook and no website give no menu and cost no page request`() = runBlocking {
        val http = Fake(wolt)
        val src = MenuSources(http)
        assertFalse(src.lookup("Tvetes Tavernette", LatLng(59.3500, 10.8700), "https://www.facebook.com/tavernettegatekjokken").hasMenu)
        assertFalse(src.lookup("Muchentuchen", LatLng(59.3600, 10.8800), null).hasMenu)
        assertTrue(http.asked.none { it.contains("facebook") })
    }

    @Test fun `a miss is kept for a while and asked again after`() = runBlocking {
        var t = 0L
        val http = Fake(wolt)
        val src = MenuSources(http) { t }
        src.lookup("Muchentuchen", LatLng(59.3600, 10.8800), null)
        val n = src.requests
        src.lookup("Muchentuchen", LatLng(59.3600, 10.8800), null)
        assertEquals(n, src.requests)
        t += MenuSources.MISS_MS + 1
        src.lookup("Muchentuchen", LatLng(59.3600, 10.8800), "https://muchentuchen.example/")
        assertEquals(n + 1, src.requests)
    }
}
