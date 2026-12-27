package app.vela.core.placedata

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Two search-list bugs seen on a phone (San Francisco restaurants): one business listed twice, and a same-named place far away lending its data. */
class ListRowBugsTest {
    @Before @After fun reset() { AppleListEnrich.clearCache() }

    private val hayes = LatLng(37.7765, -122.4242)

    /** An Apple list place: rating, photos, hours, phone. */
    private fun appleRow(name: String, at: LatLng = hayes, phone: String? = "+1 415 555 0142", address: String? = "123 Hayes St, San Francisco, CA") =
        Place(
            "apple:$name", name, at, category = "Restaurant", address = address, phone = phone, rating = 4.6, reviewCount = 620,
            hours = listOf("Monday: 5 PM–10 PM", "Tuesday: 5 PM–10 PM"), photoUrls = listOf("https://example.org/p.jpg"),
            fallbackSources = mapOf("rating" to "Apple Maps", "hours" to "Apple Maps", "photoUrls" to "Apple Maps"),
        )

    /** An open-data row: bare, with its point a little off. */
    private fun overtureRow(name: String, dLat: Double = 0.0, phone: String? = null, address: String? = null, website: String? = null) =
        Place("overture:$name", name, LatLng(hayes.lat + dLat, hayes.lng), category = "Restaurant", address = address, phone = phone, website = website)

    // --- bug 1: duplicate rows ---

    @Test fun `the same phone line makes one row, the richer one with the other's website`() {
        val apple = appleRow("Papito")
        val overture = overtureRow("Papito Hayes", dLat = 0.0015, phone = "(415) 555-0142", website = "https://example.org/papito")
        val out = AppleListEnrich.dedupe(listOf(overture, apple))
        val one = out.single()
        assertEquals("Papito", one.name) // the richer row stays
        assertEquals(4.6, one.rating!!, 0.0)
        assertEquals("https://example.org/papito", one.website) // the other's field merged in
        assertEquals("Apple Maps", one.fallbackSources["rating"])
    }

    @Test fun `the same street address with one name leading the other is one business even 300 m apart`() {
        val apple = appleRow("Papito", phone = null)
        val overture = overtureRow("Papito Hayes", dLat = 0.0027, address = "123 Hayes Street")
        assertEquals(1, AppleListEnrich.dedupe(listOf(apple, overture)).size)
    }

    @Test fun `the shared same-business name rule within 60 m is one business, beyond it is not`() {
        val apple = appleRow("Papito", phone = null, address = null)
        assertEquals(1, AppleListEnrich.dedupe(listOf(apple, overtureRow("Papito Hayes", dLat = 0.0003))).size)
        assertEquals(2, AppleListEnrich.dedupe(listOf(apple, overtureRow("Papito Hayes", dLat = 0.002))).size)
    }

    @Test fun `neighbors at one address with unrelated names stay two rows`() {
        val a = appleRow("Hayes Street Grill", phone = null)
        val b = appleRow("Zen Ramen", phone = null)
        val out = AppleListEnrich.dedupe(listOf(a, b))
        assertEquals(2, out.size)
        assertEquals(listOf("Hayes Street Grill", "Zen Ramen"), out.map { it.name })
    }

    @Test fun `a chain's toll-free number and two branches miles apart never merge`() {
        val a = appleRow("Pizza Place", phone = "1-800-555-0100", address = null)
        val b = overtureRow("Pizza Place Two", dLat = 0.0015, phone = "800 555 0100")
        assertEquals(2, AppleListEnrich.dedupe(listOf(a, b)).size)
        val farBranch = overtureRow("Pizza Place", dLat = 0.05, phone = "+1 415 555 0142")
        assertEquals(2, AppleListEnrich.dedupe(listOf(appleRow("Pizza Place"), farBranch)).size)
    }

    @Test fun `no duplicate means the same list comes back`() {
        val rows = listOf(appleRow("Papito"), overtureRow("Somewhere Else", dLat = 0.004))
        assertSame(rows, AppleListEnrich.dedupe(rows))
    }

    @Test fun `the first page lists a business once when an Apple place and a row are one`() {
        val c = ParsedPlace(
            PlaceDataSource.APPLE, "Papito", hayes, address = "123 Hayes St, San Francisco, CA", phone = "+1 415 555 0142",
            rating = RatingInfo(4.6, 620, null, true), hours = listOf("Monday: 5 PM–10 PM", "Tuesday: 5 PM–10 PM"), photoUrls = listOf("https://example.org/p.jpg"),
        )
        val row = overtureRow("Papito Hayes", dLat = 0.0015, phone = "(415) 555-0142")
        val page = AppleListEnrich.firstPage(listOf(row), listOf(c), withPhotos = true, near = hayes)
        assertEquals(1, page.size)
        assertEquals(4.6, page.single().rating!!, 0.0)
    }

    // --- bug 2: a far namesake ---

    private val nopaVillage = LatLng(6.1, 38.2) // another continent
    private val nopaRestaurant = LatLng(37.7747, -122.4378)

    @Test fun `a hit more than a kilometer from the row is dropped, a village of the same name never opens for the restaurant`() {
        val row = Place("apple:nopa", "Nopa", nopaRestaurant, address = "560 Divisadero St, San Francisco, CA")
        val village = Place("village", "Nopa", nopaVillage, placeType = "village", category = "Village")
        val restaurant = Place("rest", "Nopa", LatLng(nopaRestaurant.lat + 0.0003, nopaRestaurant.lng), category = "Restaurant")
        val hits = listOf(village, restaurant)
        assertEquals(listOf(restaurant), RowReach.near(hits, row.location))
    }

    private fun far(name: String, at: LatLng, phone: String?, address: String?) =
        ParsedPlace(PlaceDataSource.APPLE, name, at, address = address, phone = phone, rating = RatingInfo(4.6, 620, null, true), photoUrls = listOf("https://example.org/p.jpg"))

    @Test fun `the matcher refuses a same-name, same-street or same-phone match over a kilometer away`() {
        val row = Place("overture:n", "Nopa", nopaRestaurant, address = "560 Divisadero St", phone = "+1 415 555 0177")
        val onTheStreet = LatLng(nopaRestaurant.lat + 0.0, nopaRestaurant.lng)
        assertTrue(PlaceMatcher.evaluate(row, far("Nopa", onTheStreet, "+1 415 555 0177", "560 Divisadero St")).accepted)
        val twoKm = LatLng(nopaRestaurant.lat + 0.018, nopaRestaurant.lng)
        assertFalse(PlaceMatcher.evaluate(row, far("Nopa", twoKm, "+1 415 555 0177", "560 Divisadero St")).accepted)
        assertFalse(PlaceMatcher.evaluate(row, far("Nopa", nopaVillage, "+1 415 555 0177", "560 Divisadero St")).accepted)
        // Within a kilometer an open-data point that sits off its store still matches by street.
        val nearButOff = LatLng(nopaRestaurant.lat + 0.006, nopaRestaurant.lng)
        assertTrue(PlaceMatcher.evaluate(row, far("Nopa", nearButOff, null, "560 Divisadero Street")).accepted)
    }

    @Test fun `a row takes no fields from a far candidate`() {
        val row = Place("overture:n", "Nopa", nopaRestaurant, category = "Restaurant", address = "560 Divisadero St")
        val farOne = far("Nopa", nopaVillage, null, "560 Divisadero St")
        assertSame(row, AppleListEnrich.enrich(row, listOf(farOne), withPhotos = true))
        val nearOne = far("Nopa", LatLng(nopaRestaurant.lat + 0.0002, nopaRestaurant.lng), null, "560 Divisadero St")
        assertEquals(4.6, AppleListEnrich.enrich(row, listOf(nearOne), withPhotos = true).rating!!, 0.0)
    }

    // --- the position check on a kept details entry, and the row's rating carrying over ---

    @Test fun `a kept entry answers only a lookup within a kilometer of the position it was fetched for`() {
        assertTrue(RowReach.holds(nopaRestaurant, LatLng(nopaRestaurant.lat + 0.001, nopaRestaurant.lng)))
        assertFalse(RowReach.holds(nopaRestaurant, nopaVillage)) // an id reused by a far place is a miss
        assertTrue(RowReach.holds(null, nopaVillage)) // an entry or a lookup with no position is not refused
        assertTrue(RowReach.holds(nopaRestaurant, null))
    }

    private val bingRating = FallbackDetails(rating = Sourced(RatingInfo(4.4, 428, null, true), PlaceDataSource.BING), confidence = mapOf(PlaceDataSource.BING to 1.0))

    @Test fun `a place opened from a row keeps the row's rating and source when another source answers later`() {
        val row = appleRow("Zuni") // Apple 4.6 (620)
        val duckRow = row.copy(rating = 4.3, reviewCount = 2665, fallbackSources = row.fallbackSources + ("rating" to "DuckDuckGo"))
        for (r in listOf(row, duckRow)) {
            val opened = PlaceFallbackMerge.holdRowRating(r)
            val after = PlaceFallbackMerge.apply(opened, bingRating, 0L)
            assertEquals(r.rating!!, after.rating!!, 0.0)
            assertEquals(r.reviewCount, after.reviewCount)
            assertEquals(r.fallbackSources["rating"], after.fallbackSources["rating"])
        }
        // Not held, the later answer still replaces it (the merge rule every other place keeps).
        assertEquals(4.4, PlaceFallbackMerge.apply(row, bingRating, 0L).rating!!, 0.0)
    }

    @Test fun `holding changes nothing for a row with no fallback rating, and Google's rating still takes over`() {
        val bare = Place("overture:z", "Zuni Cafe", hayes, category = "Restaurant")
        assertSame(bare, PlaceFallbackMerge.holdRowRating(bare))
        val googleRated = bare.copy(rating = 4.5, reviewCount = 100)
        assertSame(googleRated, PlaceFallbackMerge.holdRowRating(googleRated))
        val held = PlaceFallbackMerge.holdRowRating(appleRow("Zuni"))
        assertSame(held, PlaceFallbackMerge.holdRowRating(held))
        val back = PlaceFallbackMerge.reclaim(held, app.vela.core.model.PlaceDetails(rating = 4.1))
        assertNull(back.rating)
        assertFalse(PlaceFallbackMerge.ROW_RATING in back.fallbackSources)
        assertEquals(4.4, PlaceFallbackMerge.apply(back, bingRating, 0L).rating!!, 0.0)
    }

    @Test fun `a kept row answer is not given to a row more than a kilometer from the one it was kept for`() {
        val details = FallbackDetails(rating = Sourced(RatingInfo(4.6, 620, null, true), PlaceDataSource.APPLE))
        AppleListEnrich.rememberRow("k", details, row = nopaRestaurant)
        assertNotNull(AppleListEnrich.cachedRow("k", row = LatLng(nopaRestaurant.lat + 0.001, nopaRestaurant.lng)))
        assertNull(AppleListEnrich.cachedRow("k", row = nopaVillage))
        assertNotNull(AppleListEnrich.cachedRow("k")) // no row asked about: as before
    }
}
