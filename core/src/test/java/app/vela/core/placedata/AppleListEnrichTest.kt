package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.net.GoogleUsage
import app.vela.core.util.PlaceNames
import app.vela.core.util.PlaceZones
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant

/** Search rows under No Google: one Apple list answer fills rating, price, hours and photos (fixture: restaurants in San Francisco). */
class AppleListEnrichTest {
    private val list = AppleMapsPlaces.parse(Fixtures.text("apple_list_restaurants_sf.json"))
    private fun apple(name: String) = list.first { it.name == name }

    /** A row as Vela's own data gives it: name, class, a point a few meters off Apple's, no rating, price, hours or photo. */
    private fun row(name: String, of: String = name, dLat: Double = 0.0001, id: String = "ov:$name"): Place {
        val c = apple(of).location!!
        return Place(id, name, LatLng(c.lat + dLat, c.lng), category = "Restaurant")
    }

    @Before @After fun reset() { AppleListEnrich.clearCache(); PlaceZones.clear() }

    private fun googleTotal() = GoogleUsage.snapshot().values.sumOf { it.values.sum() }

    @Test fun `the trimmed list reply parses in Apple's order`() {
        assertEquals(listOf("Zuni Café", "Rich Table", "The Bird", "Doppio Zero", "Souvla"), list.map { it.name })
    }

    @Test fun `Apple's price range reads as currency symbols and a level`() {
        assertEquals("$$$", apple("Zuni Café").priceText); assertEquals(3, apple("Zuni Café").priceLevel)
        assertEquals("$$", apple("Doppio Zero").priceText); assertEquals(2, apple("Doppio Zero").priceLevel)
        assertNull(apple("Souvla").priceText); assertNull(apple("Souvla").priceLevel)
    }

    @Test fun `a matched row takes rating count price hours and photos`() {
        val zuni = row("Zuni Café")
        val out = AppleListEnrich.merge(listOf(zuni), list, withPhotos = true).single()
        assertEquals(4.6, out.rating!!, 1e-9)
        assertEquals(8460, out.reviewCount)
        assertEquals("$$$", out.priceText); assertEquals(3, out.priceLevel)
        assertEquals(7, out.hours.size)
        assertTrue(out.photoUrls.isNotEmpty())
        assertEquals("Apple Maps", out.fallbackSources["rating"]); assertEquals("Apple Maps", out.fallbackSources["hours"])
        assertEquals("Apple Maps", out.fallbackSources["photoUrls"])
        assertEquals("Restaurant", out.category) // what the row had stays
    }

    @Test fun `Apple's own 0 to 100 score is never a star rating`() {
        val out = AppleListEnrich.merge(listOf(row("The Bird")), list, withPhotos = true).single()
        assertNull(out.rating)
        assertTrue(out.hours.size >= 2)
    }

    @Test fun `photos stay out when photos are off`() {
        val out = AppleListEnrich.merge(listOf(row("Rich Table")), list, withPhotos = false).single()
        assertTrue(out.photoUrls.isEmpty())
        assertEquals(4.8, out.rating!!, 1e-9)
    }

    @Test fun `a field the row already has is never replaced`() {
        val mine = row("Zuni Café").copy(rating = 3.0, reviewCount = 5, hours = listOf("Monday: 9 AM–5 PM", "Tuesday: 9 AM–5 PM"), photoUrls = listOf("https://example.org/a.jpg"))
        val out = AppleListEnrich.merge(listOf(mine), list, true).single()
        assertEquals(3.0, out.rating!!, 0.0); assertEquals(5, out.reviewCount)
        assertEquals(mine.hours, out.hours); assertEquals(mine.photoUrls, out.photoUrls)
        assertEquals("$$$", out.priceText) // only the missing price came in
        assertNull(out.fallbackSources["rating"])
    }

    @Test fun `no guessing, a far point or another distinctive name is not a match`() {
        val rows = listOf(
            row("Zuni Café", dLat = 0.004, id = "ov:far"), // about 440 m away, no street address on the row
            row("Zuni Fish", of = "Zuni Café"),            // another distinctive word
        )
        assertSame(rows, AppleListEnrich.merge(rows, list, true))
    }

    @Test fun `with no change the same list comes back, and a closed listing leaves its row alone`() {
        val rows = listOf(row("Souvla").copy(rating = 4.0, priceText = "$$", hours = List(7) { "Monday: 9 AM–5 PM" }, photoUrls = listOf("https://example.org/a.jpg")))
        assertSame(rows, AppleListEnrich.merge(rows, list, true))
        val closed = list.map { if (it.name == "Souvla") it.copy(permanentlyClosed = true) else it }
        val bare = listOf(row("Souvla"))
        assertSame(bare, AppleListEnrich.merge(bare, closed, true))
    }

    @Test fun `a dropped pin and a bare area are not asked for`() {
        val pin = Place("pin:1", "Zuni Café", apple("Zuni Café").location!!)
        assertFalse(AppleListEnrich.eligible(pin))
        val rows = listOf(pin)
        assertSame(rows, AppleListEnrich.merge(rows, list, true))
    }

    @Test fun `never asked offline, under Low data or on a low-RAM phone, and not when every row is full`() {
        val rows = listOf(row("Zuni Café"))
        assertTrue(AppleListEnrich.allowed(false, false, false, "restaurants", rows))
        assertFalse(AppleListEnrich.allowed(true, false, false, "restaurants", rows))
        assertFalse(AppleListEnrich.allowed(false, true, false, "restaurants", rows))
        assertFalse(AppleListEnrich.allowed(false, false, true, "restaurants", rows))
        assertFalse(AppleListEnrich.allowed(false, false, false, " ", rows))
        val full = rows.map { it.copy(rating = 4.0, priceText = "$", hours = List(7) { d -> "Monday: 9 AM–5 PM" }, photoUrls = listOf("https://example.org/a.jpg")) }
        assertFalse(AppleListEnrich.allowed(false, false, false, "restaurants", full))
    }

    @Test fun `the span follows the view within 0_02 and 0_1 degrees`() {
        assertEquals(0.02, AppleListEnrich.spanDegrees(null), 1e-9)
        assertEquals(0.02, AppleListEnrich.spanDegrees(400.0), 1e-9)
        assertEquals(0.045, AppleListEnrich.spanDegrees(4995.0), 1e-3)
        assertEquals(0.1, AppleListEnrich.spanDegrees(500_000.0), 1e-9)
    }

    /** Records every request and answers the list fixture; the counter proves Google is never asked. */
    private class Spy(val answers: MutableList<String?>) : PlaceHttp {
        val requests = ArrayList<PlaceRequest>()
        override suspend fun fetch(req: PlaceRequest): String? { requests += req; return if (answers.isEmpty()) null else answers.removeAt(0) }
    }

    @Test fun `one Apple request, no Google request, and the answer is cached per search`() = runBlocking {
        GoogleUsage.reset()
        val before = googleTotal()
        val spy = Spy(mutableListOf(Fixtures.text("apple_list_restaurants_sf.json")))
        val at = LatLng(37.7749, -122.4194)
        val first = AppleListEnrich.candidates(spy, "restaurants", at, 2000.0, nowMs = 1_000L)
        val second = AppleListEnrich.candidates(spy, "Restaurants", at, 2000.0, nowMs = 60_000L)
        assertEquals(5, first.size); assertEquals(first, second)
        assertEquals(1, spy.requests.size)
        val req = spy.requests.single()
        assertTrue(req.url.startsWith("https://maps.apple.com/"))
        assertTrue(spy.requests.none { GoogleUsage.isGoogle(java.net.URI(it.url).host) })
        assertTrue(req.jsonBody!!.contains("\"latitudeDelta\":0.02"))
        assertEquals(before, googleTotal())
        // a later search of the same text over the same view after the cache time asks again
        spy.answers += Fixtures.text("apple_list_restaurants_sf.json")
        AppleListEnrich.candidates(spy, "restaurants", at, 2000.0, nowMs = 1_000L + 11 * 60_000L)
        assertEquals(2, spy.requests.size)
        assertEquals(before, googleTotal())
    }

    @Test fun `an unanswered request gives no candidates and is not cached`() = runBlocking {
        val spy = Spy(mutableListOf(null, Fixtures.text("apple_list_restaurants_sf.json")))
        val at = LatLng(37.7749, -122.4194)
        assertTrue(AppleListEnrich.candidates(spy, "restaurants", at, 2000.0, nowMs = 1L).isEmpty())
        assertEquals(5, AppleListEnrich.candidates(spy, "restaurants", at, 2000.0, nowMs = 2L).size)
        assertEquals(2, spy.requests.size)
    }

    // ---- a row that the list answer left bare asks for itself: Apple by name and street, Bing second ----

    private class Routed(val appleBody: String?, val bingBody: String?, val boom: Boolean = false) : PlaceHttp {
        val urls = ArrayList<String>(); val bodies = ArrayList<String?>()
        override suspend fun fetch(req: PlaceRequest): String? {
            urls += req.url; bodies += req.jsonBody
            if (boom) error("network down")
            return if (req.url.contains("apple.com")) appleBody else bingBody
        }
    }

    private val appleList get() = Fixtures.text("apple_list_restaurants_sf.json")
    private fun bingEntity(title: String, at: LatLng) = "<div data-entity=\"{&quot;entity&quot;:{&quot;title&quot;:&quot;$title&quot;," +
        "&quot;ratingValue&quot;:4.7,&quot;ratingCount&quot;:&quot;1,204&quot;,&quot;imageUrl&quot;:&quot;https://th.bing.com/th/id/OLC.abc&quot;}," +
        "&quot;routablePoint&quot;:{&quot;latitude&quot;:${at.lat},&quot;longitude&quot;:${at.lng}}}\"></div>"
    private fun streetRow(name: String, at: LatLng) = Place("ov:$name", name, at, category = "Restaurant", address = "1658 Market St, San Francisco, CA")

    @Test fun `a bare row asks Apple by name and street and fills rating price hours and photos`() = runBlocking {
        val at = apple("Zuni Café").location!!
        val row = streetRow("Zuni Café", at)
        val http = Routed(appleList, null)
        val fb = AppleListEnrich.lookupRow(row, http)!!
        assertEquals(1, http.urls.size)
        assertTrue(http.bodies.single()!!.contains("Zuni Café 1658 Market St"))
        assertTrue(http.urls.none { GoogleUsage.isGoogle(java.net.URI(it).host) })
        val out = PlaceFallbackMerge.apply(row, fb, 0L, withMedia = true)
        assertEquals(4.6, out.rating!!, 1e-9); assertEquals("$$$", out.priceText); assertTrue(out.hours.size >= 2); assertTrue(out.photoUrls.isNotEmpty())
        assertEquals("America/Los_Angeles", PlaceZones.zoneFor(row)!!.id) // the place's own zone, for the card's status
    }

    @Test fun `Bing is asked only when Apple has no match`() = runBlocking {
        val at = LatLng(37.7765, -122.4372)
        val row = streetRow("Nopa", at)
        val http = Routed(appleList, bingEntity("Nopa", at))
        val fb = AppleListEnrich.lookupRow(row, http)!!
        assertEquals(2, http.urls.size)
        assertTrue(http.urls[0].contains("apple.com")); assertTrue(http.urls[1].contains("bing.com"))
        assertEquals(PlaceDataSource.BING, fb.rating!!.source)
        assertEquals(4.7, PlaceFallbackMerge.apply(row, fb, 0L).rating!!, 1e-9)
        assertTrue(http.urls.none { GoogleUsage.isGoogle(java.net.URI(it).host) })
        // an Apple hit never asks Bing
        val hit = Routed(appleList, bingEntity("Rich Table", at))
        AppleListEnrich.lookupRow(streetRow("Rich Table", apple("Rich Table").location!!), hit)
        assertEquals(1, hit.urls.size)
    }

    @Test fun `neither source knowing the place, or a failing network, gives nothing`() = runBlocking {
        val row = streetRow("Nopa", LatLng(37.7765, -122.4372))
        assertNull(AppleListEnrich.lookupRow(row, Routed(appleList, "<html></html>")))
        assertNull(AppleListEnrich.lookupRow(row, Routed(null, null)))
        assertNull(AppleListEnrich.lookupRow(row, Routed(appleList, null, boom = true)))
    }

    @Test fun `the per-place cache keeps an answer 24 hours and a miss 5 minutes`() = runBlocking {
        val row = streetRow("Zuni Café", apple("Zuni Café").location!!)
        val fb = AppleListEnrich.lookupRow(row, Routed(appleList, null))
        AppleListEnrich.rememberRow("zuni", fb, nowMs = 1_000L)
        AppleListEnrich.rememberRow("nopa", null, nowMs = 1_000L)
        assertSame(fb, AppleListEnrich.cachedRow("zuni", nowMs = 23 * 3_600_000L)!!.details)
        assertNull(AppleListEnrich.cachedRow("zuni", nowMs = 25 * 3_600_000L))
        assertNotNull(AppleListEnrich.cachedRow("nopa", nowMs = 4 * 60_000L))
        assertNull(AppleListEnrich.cachedRow("nopa", nowMs = 6 * 60_000L))
    }

    @Test fun `only rows with no rating or no photo ask for themselves`() {
        val full = row("Zuni Café").copy(rating = 4.0, photoUrls = listOf("https://example.org/a.jpg"))
        assertFalse(AppleListEnrich.needsRowLookup(full, true))
        assertTrue(AppleListEnrich.needsRowLookup(full.copy(rating = null), true))
        assertTrue(AppleListEnrich.needsRowLookup(full.copy(photoUrls = emptyList()), true))
        assertFalse(AppleListEnrich.needsRowLookup(full.copy(photoUrls = emptyList()), false)) // photos off: not a reason to ask
        assertFalse(AppleListEnrich.needsRowLookup(Place("pin:1", "x", LatLng(37.77, -122.42)), true))
    }

    // ---- names: entities, trading names, and the queries a row sends ----

    @Test fun `character references in a name are read, up to three layers deep`() {
        assertEquals("T & L Angels", PlaceNames.unescapeEntities("T &amp; L Angels"))
        assertEquals("T & L Angels", PlaceNames.unescapeEntities("T &amp;amp; L Angels"))
        assertEquals("O'Farrell Cafe", PlaceNames.unescapeEntities("O&#39;Farrell Cafe"))
        assertEquals("O'Farrell Cafe", PlaceNames.unescapeEntities("O&#x27;Farrell Cafe"))
        assertEquals("Ben & Jerry's", PlaceNames.unescapeEntities("Ben & Jerry's")) // a bare ampersand stays
        assertEquals("AT&T Store", PlaceNames.unescapeEntities("AT&T Store"))
    }

    @Test fun `the trading name sets aside Dba and a closing legal form`() {
        assertEquals("Mocca", PlaceNames.trading("Bahram Khadjenouri Dba Mocca"))
        assertEquals("Burger Bar San Francisco", PlaceNames.trading("Burger Bar San Francisco Llc"))
        assertEquals("Acme Grill", PlaceNames.trading("Acme Grill, Inc."))
        assertEquals("Acme Grill", PlaceNames.trading("Acme Grill Co."))
        assertEquals("Davis Food Co-op", PlaceNames.trading("Davis Food Co-op"))
        assertEquals("Llc", PlaceNames.trading("Llc")) // a name that would vanish stays
    }

    @Test fun `names with entities, Dba or a legal form still match their trading name`() {
        assertEquals(1.0, PlaceMatcher.nameScore("T &amp; L Angels Llc", "T & L Angels"), 0.0)
        assertEquals(1.0, PlaceMatcher.nameScore("Bahram Khadjenouri Dba Mocca", "Mocca"), 0.0)
        assertEquals(0.0, PlaceMatcher.nameScore("Mocca Dba Other", "Mocca"), 0.0)
    }

    @Test fun `a row with a house number asks by name and street, one without by name and town`() {
        val at = LatLng(37.7879, -122.4075)
        val numbered = Place("a", "Mocca Dba Bean", at, address = "175 Maiden Ln, San Francisco")
        assertEquals("Bean 175 Maiden Ln", AppleListEnrich.rowAppleQuery(numbered))
        val noNumber = Place("b", "Ula", at, address = "Post Street, San Francisco, CA 94102, USA")
        assertEquals("Ula San Francisco", AppleListEnrich.rowAppleQuery(noNumber))
        assertEquals("Ula San Francisco", AppleListEnrich.rowAppleQuery(Place("c", "Ula", at, address = "San Francisco")))
        assertEquals("Ula", AppleListEnrich.rowAppleQuery(Place("d", "Ula", at)))
        assertEquals("Ula", AppleListEnrich.rowBingQuery(noNumber)) // Bing's request already carries the row's coordinates
        assertTrue(AppleListEnrich.rowBingQuery(numbered).startsWith("Bean 175 Maiden Ln"))
    }

    @Test fun `an entry that is only an address point never counts`() {
        val addr = ParsedPlace(PlaceDataSource.APPLE, "175 Maiden Ln", LatLng(37.7879, -122.4075), address = "175 Maiden Ln, San Francisco, CA")
        assertTrue(AppleListEnrich.isAddressPoint(addr))
        assertFalse(AppleListEnrich.isAddressPoint(addr.copy(name = "5 Guys Burgers")))
        val row = Place("r", "175 Maiden Ln", LatLng(37.7879, -122.4075), category = "Restaurant")
        assertNull(PlaceMatcher.best(row, listOf(addr).filterNot(AppleListEnrich::isAddressPoint)))
    }

    @Test fun `a close candidate that is the row's name plus generic words is its place, a different business is not`() {
        val at = LatLng(37.7879, -122.4075)
        val near = LatLng(at.lat + 0.0001, at.lng) // about 11 m
        fun cand(n: String, p: LatLng = near) = ParsedPlace(PlaceDataSource.APPLE, n, p)
        assertEquals("Macy's", AppleListEnrich.rowMatch(Place("m", "Macy's Union Square", at), listOf(cand("Macy's")))!!.first.name)
        assertEquals("Carrot", AppleListEnrich.rowMatch(Place("c", "Carrot Express", at), listOf(cand("Carrot")))!!.first.name)
        val row = Place("r", "Ula", at, category = "Restaurant")
        assertNull(AppleListEnrich.rowMatch(row, listOf(cand("Zuni Cafe"))))
        assertNull(AppleListEnrich.rowMatch(Place("m", "Macy's Union Square", at), listOf(cand("Macy's", LatLng(at.lat + 0.001, at.lng))))) // 110 m away
        assertEquals(1.0, AppleListEnrich.rowMatch(row, listOf(cand("Ula")))!!.second, 0.5) // the strict rule still goes first
    }

    // ---- the first page: Apple's own places as rows, rich first, nothing moves later ----

    private fun overtureRow(name: String, dLat: Double, id: String) = Place(id, name, LatLng(37.7736 + dLat, -122.4217), category = "Restaurant")

    @Test fun `Apple places that match no row are added once, matched ones enrich their row`() {
        val zuni = row("Zuni Café")                                  // matches Apple's Zuni Café
        val far = overtureRow("Some Overture Diner", 0.02, "ov:diner") // matches nothing
        val page = AppleListEnrich.firstPage(listOf(far, zuni), list, withPhotos = true, near = LatLng(37.7749, -122.4194))
        assertEquals(2 + 4, page.size) // both rows kept, the 4 other Apple places added
        assertEquals(1, page.count { it.name == "Zuni Café" }) // not listed twice
        assertEquals(4.6, page.first { it.id == zuni.id }.rating!!, 1e-9)
        val added = page.filter { it.id.startsWith("apple:") }
        assertEquals(setOf("Rich Table", "The Bird", "Doppio Zero", "Souvla"), added.map { it.name }.toSet())
        assertTrue(added.all { it.distanceMeters != null && it.fallbackSources.isNotEmpty() })
        assertEquals(4.8, added.first { it.name == "Rich Table" }.rating!!, 1e-9)
        assertNull(added.first { it.name == "The Bird" }.rating) // Apple's own 0..100 score is no star rating
    }

    @Test fun `rows are ordered rich first, the order inside a group holds, no row is dropped`() {
        fun p(id: String, r: Double?, photo: Boolean) = Place(id, id, LatLng(37.77, -122.42), rating = r, photoUrls = if (photo) listOf("https://example.org/$id.jpg") else emptyList())
        val rows = listOf(p("bare1", null, false), p("photo1", null, true), p("both1", 4.0, true), p("rating1", 4.5, false), p("bare2", null, false), p("both2", 3.0, true), p("photo2", null, true))
        val out = AppleListEnrich.richFirst(rows)
        assertEquals(listOf("both1", "both2", "photo1", "rating1", "photo2", "bare1", "bare2"), out.map { it.id })
        assertEquals(rows.map { it.id }.toSet(), out.map { it.id }.toSet())
    }

    @Test fun `a late fill never reorders the page`() {
        val page = AppleListEnrich.richFirst(listOf(row("Zuni Café"), row("Nopa", of = "Rich Table", id = "ov:nopa"), row("Rich Table")))
        val ids = page.map { it.id }
        // a later answer fills fields of the same rows: merge keeps every row at its index
        val filled = AppleListEnrich.merge(page, list, withPhotos = true)
        assertEquals(ids, filled.map { it.id })
        // the page is built once: a row without a rating stays where it was when a rating arrives
        val last = filled.last()
        val rated = filled.toMutableList().also { it[it.lastIndex] = last.copy(rating = 5.0, photoUrls = listOf("https://example.org/x.jpg")) }
        assertEquals(ids, rated.map { it.id })
    }

    @Test fun `with no Apple answer the page is the rows as they were`() {
        val rows = listOf(row("Zuni Café"))
        assertSame(rows, AppleListEnrich.firstPage(rows, emptyList(), true, null))
    }

    // ---- closed places leave, junk sinks, a failed lookup is not a miss ----

    @Test fun `a row whose Apple place is closed for good is dropped, with the Apple candidate or by its own flag`() {
        val closedApple = list.map { if (it.name == "Souvla") it.copy(permanentlyClosed = true) else it }
        val souvla = row("Souvla"); val zuni = row("Zuni Café"); val flagged = row("Rich Table").copy(permanentlyClosed = true)
        val page = AppleListEnrich.firstPage(listOf(souvla, zuni, flagged), closedApple, true, null)
        assertEquals(listOf("Zuni Café"), page.filter { !it.id.startsWith("apple:") }.map { it.name })
        assertTrue(page.none { it.name == "Souvla" }) // and Apple's own closed place is never added
        val untouched = listOf(zuni)
        assertSame(untouched, AppleListEnrich.dropClosed(untouched, closedApple))
    }

    @Test fun `legal-entity and office rows with no restaurant evidence sink below the bare rows, none is deleted`() {
        val at = LatLng(37.7766, -122.4241)
        fun bare(id: String, name: String, cat: String) = Place(id, name, at, category = cat)
        val rows = listOf(
            bare("a", "425 A Hayes Llc", "Real estate"), bare("b", "Corner Bistro", "Restaurant"), bare("c", "Macy Office Of Design", "Design office"),
            bare("d", "Noodle House", "Eat and drink"), bare("e", "Pasta Place", "Italian restaurant").copy(rating = 4.0),
        )
        assertEquals(listOf("e", "b", "d", "a", "c"), AppleListEnrich.richFirst(rows).map { it.id })
    }

    @Test fun `a source that did not answer is a failure to retry soon, a source that knew nothing is a miss for minutes`() = runBlocking {
        val row = streetRow("Nopa", LatLng(37.7765, -122.4372))
        assertTrue(AppleListEnrich.lookupRowChecked(row, Routed(null, null)).failed)
        assertTrue(AppleListEnrich.lookupRowChecked(row, Routed(appleList, null, boom = true)).failed)
        val miss = AppleListEnrich.lookupRowChecked(row, Routed(appleList, "<html></html>"))
        assertNull(miss.details); assertFalse(miss.failed)
        AppleListEnrich.rememberRow("f", null, nowMs = 0L, failed = true)
        AppleListEnrich.rememberRow("m", null, nowMs = 0L)
        assertNull(AppleListEnrich.cachedRow("f", nowMs = 40_000L)); assertNotNull(AppleListEnrich.cachedRow("m", nowMs = 40_000L))
    }

    // ---- the card's status line, from the hours ----

    private val week = List(7) { i -> "${HoursText.DAYS[i]}: 11 AM–10 PM" }
    private fun placeWithHours(meters: Double? = null) = Place("ov:x", "Zuni Café", LatLng(37.77359, -122.421669), hours = week, distanceMeters = meters)
    private val mondayTenAmPacific = Instant.parse("2026-12-07T18:00:00Z").toEpochMilli()

    @Test fun `the status reads the place's own zone when it is known`() {
        val p = placeWithHours(8_900_000.0) // the phone is in another country: the place's zone still rules
        PlaceZones.learn(null, p.location.lat, p.location.lng, "America/Los_Angeles")
        assertEquals("Closed · Opens 11 AM" to false, AppleListEnrich.resultStatus(p, mondayTenAmPacific))
        assertEquals("Open · Closes 10 PM" to true, AppleListEnrich.resultStatus(p, mondayTenAmPacific + 2 * 3_600_000L))
    }

    @Test fun `with no zone known a far place shows no status and a near one reads the phone clock`() {
        assertNull(AppleListEnrich.resultStatus(placeWithHours(8_900_000.0), mondayTenAmPacific))
        assertNull(AppleListEnrich.resultStatus(placeWithHours(), mondayTenAmPacific))
        assertNotNull(AppleListEnrich.resultStatus(placeWithHours(800.0), mondayTenAmPacific))
    }

    @Test fun `a ready-made status, a closure or no hours leaves the card as it is`() {
        val p = placeWithHours()
        PlaceZones.learn(null, p.location.lat, p.location.lng, "America/Los_Angeles")
        assertNull(AppleListEnrich.resultStatus(p.copy(statusText = "Open"), mondayTenAmPacific))
        assertNull(AppleListEnrich.resultStatus(p.copy(temporarilyClosed = true), mondayTenAmPacific))
        assertNull(AppleListEnrich.resultStatus(p.copy(hours = emptyList()), mondayTenAmPacific))
    }

    // ---- the place page's header price ----

    private fun accepted(name: String) = Accepted(apple(name), 0.9)

    @Test fun `the details path carries Apple's price range to the header and never over a Google value`() {
        val fb = FallbackMerge.merge(accepted("Zuni Café"), null)
        assertEquals("$$$", fb.price!!.value.first); assertEquals(3, fb.price!!.value.second); assertEquals(PlaceDataSource.APPLE, fb.price!!.source)
        val bare = Place("ov:z", "Zuni Café", LatLng(37.77359, -122.421669), category = "Restaurant")
        val filled = PlaceFallbackMerge.apply(bare, fb, 0L)
        assertEquals("$$$", filled.priceText); assertEquals(3, filled.priceLevel); assertEquals("Apple Maps", filled.fallbackSources["priceText"])
        // Google's own "CA$20-30" style value is never replaced, and a price a result row carried stays.
        val google = bare.copy(priceText = "$20–30", priceLevel = 3)
        assertSame(google.priceText, PlaceFallbackMerge.apply(google, fb, 0L).priceText)
        assertNull(PlaceFallbackMerge.apply(google, fb, 0L).fallbackSources["priceText"])
        // A place Apple states no price for gets none; Souvla has no price range.
        assertNull(PlaceFallbackMerge.apply(bare, FallbackMerge.merge(accepted("Souvla"), null), 0L).priceText)
    }

    @Test fun `Google's price replaces Apple's when it arrives later`() {
        val fb = FallbackMerge.merge(accepted("Doppio Zero"), null)
        val filled = PlaceFallbackMerge.apply(Place("ov:d", "Doppio Zero", LatLng(37.78, -122.42), category = "Restaurant"), fb, 0L)
        assertEquals("$$", filled.priceText)
        val back = PlaceFallbackMerge.reclaim(filled, app.vela.core.model.PlaceDetails(priceText = "$10–20"))
        assertNull(back.priceText); assertNull(back.priceLevel); assertNull(back.fallbackSources["priceText"])
        // With no Google price the Apple one stays through the reclaim.
        assertEquals("$$", PlaceFallbackMerge.reclaim(filled, app.vela.core.model.PlaceDetails()).priceText)
    }

    // ---- the photo strip under No Google ----

    @Test fun `the strip keeps Apple and Bing links and drops Google's`() {
        val urls = listOf(
            "https://is1-ssl.mzstatic.com/image/thumb/a/800x600bb.jpg", "https://lh3.googleusercontent.com/p/abc=w400",
            "https://th.bing.com/th/id/x", "https://streetviewpixels-pa.googleapis.com/v1/thumbnail?x=1", "not a url",
        )
        assertEquals(listOf(urls[0], urls[2]), PlaceFallbackMerge.nonGooglePhotos(urls))
    }
}
