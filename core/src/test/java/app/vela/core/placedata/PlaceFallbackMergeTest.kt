package app.vela.core.placedata

import app.vela.core.model.PlaceDetails
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceFallbackMergeTest {
    private class Fake(val apple: String, val bing: String) : PlaceHttp {
        override suspend fun fetch(req: PlaceRequest): String? =
            Fixtures.text(if (req.url.contains("apple.com")) apple else bing)
    }

    private val now = 1_795_000_000L // Nov 2026

    private fun hospital() = runBlocking { fetchFallbackDetails(Fixtures.ucdmc, Fake("apple_ucdmc.json", "bing_ucdmc.html")) }
    private fun coop() = runBlocking { fetchFallbackDetails(Fixtures.coop, Fake("apple_coop.json", "bing_coop.html")) }

    @Test fun `a hospital with only a name gains the emergency room row with 24 hour hours and the sources`() {
        val p = PlaceFallbackMerge.apply(Fixtures.ucdmc, hospital(), now)
        val er = p.specialHours.single()
        assertEquals("Emergency room", er.label)
        assertEquals("Open 24 hours", er.uniformText)
        assertEquals("Apple Maps", p.fallbackSources["specialHours"])
        assertEquals("Apple Maps", p.fallbackSources["hours"])
        assertEquals(7, p.hours.size)
        assertEquals("Apple Maps", p.fallbackSources["phone"])
    }

    @Test fun `Google values win and only the empty fields are filled`() {
        val google = Fixtures.coop.copy(
            phone = "(530) 555-0100", hours = List(7) { "Day $it: 8 AM-9 PM" }, rating = 4.7, reviewCount = 900,
            category = "Grocery store", statusText = "Open",
        )
        val p = PlaceFallbackMerge.apply(google, coop(), now)
        assertEquals("(530) 555-0100", p.phone)
        assertEquals("Day 0: 8 AM-9 PM", p.hours[0])
        assertEquals(4.7, p.rating!!, 0.0)
        assertEquals(900, p.reviewCount)
        assertEquals("Open", p.statusText)
        assertFalse(p.fallbackSources.keys.any { it in setOf("phone", "hours", "rating", "category", "statusText") })
        assertEquals("Apple Maps", p.fallbackSources["website"])
    }

    @Test fun `a stripped one line hours list is replaced and a later Google reply takes the fields back`() {
        val stripped = Fixtures.coop.copy(hours = listOf("Monday: 7 AM-10 PM"))
        val filled = PlaceFallbackMerge.apply(stripped, coop(), now)
        assertEquals(7, filled.hours.size)
        assertEquals("Apple Maps", filled.fallbackSources["hours"])
        assertEquals(4.1, filled.rating!!, 0.0)
        val d = PlaceDetails(hours = List(7) { "Day $it: 6 AM-11 PM" }, phone = "(530) 555-0199", rating = 4.4)
        val back = PlaceFallbackMerge.reclaim(filled, d)
        assertTrue(back.hours.isEmpty())
        assertNull(back.phone)
        assertNull(back.rating)
        assertNull(back.fallbackSources["hours"])
        assertNull(back.fallbackSources["phone"])
        assertEquals("Apple Maps", back.fallbackSources["website"]) // Google's reply did not carry one
    }

    @Test fun `a Monday first week is turned to start today, the line the sheet reads as today's`() {
        val week = HoursText.lines(List(7) { listOf("9 AM-5 PM") })
        assertEquals("Thursday: 9 AM-5 PM", PlaceFallbackMerge.todayFirst(week, 3).first())
        assertEquals("Wednesday: 9 AM-5 PM", PlaceFallbackMerge.todayFirst(week, 3).last())
        assertSame(week, PlaceFallbackMerge.todayFirst(week, 7))
        assertEquals(listOf("Open 24 hours"), PlaceFallbackMerge.todayFirst(listOf("Open 24 hours"), 3))
    }

    @Test fun `applying twice changes nothing and an empty result leaves the place untouched`() {
        val once = PlaceFallbackMerge.apply(Fixtures.coop, coop(), now)
        assertEquals(once, PlaceFallbackMerge.apply(once, coop(), now))
        assertSame(Fixtures.peets, PlaceFallbackMerge.apply(Fixtures.peets, FallbackDetails(), now))
    }

    @Test fun `Apple own 0 to 100 score is never put into the star rating`() {
        val p = PlaceFallbackMerge.apply(Fixtures.ucdmc, hospital(), now)
        assertNull(p.rating)
        assertNull(p.fallbackSources["rating"])
    }

    @Test fun `a holiday set shows only while it is current or within a week`() {
        val set = SpecialHours(now - 3600, now + 3 * 86_400, List(7) { "${HoursText.DAYS[it]}: Closed" })
        val far = SpecialHours(now + 30 * 86_400, now + 37 * 86_400, List(7) { "${HoursText.DAYS[it]}: 9 AM-5 PM" })
        val old = SpecialHours(now - 10 * 86_400, now - 3 * 86_400, List(7) { "${HoursText.DAYS[it]}: 9 AM-5 PM" })
        val fb = FallbackDetails(specialHours = Sourced(listOf(set, far, old), PlaceDataSource.APPLE), confidence = mapOf(PlaceDataSource.APPLE to 0.9))
        val rows = PlaceFallbackMerge.apply(Fixtures.coop, fb, now).specialHours
        assertEquals(1, rows.size)
        assertEquals("Special hours", rows[0].label)
        assertEquals("Closed", rows[0].uniformText)
    }

    @Test fun `a closure from the fallback applies only while Google shows no status and no hours`() {
        val closed = runBlocking { fetchFallbackDetails(Fixtures.redrum, Fake("apple_redrum.json", "bing_redrum.html")) }
        val silent = PlaceFallbackMerge.apply(Fixtures.redrum, closed, now)
        assertTrue(silent.permanentlyClosed)
        assertEquals("Apple Maps", silent.fallbackSources["closure"])
        val live = PlaceFallbackMerge.apply(Fixtures.redrum.copy(statusText = "Open", hours = List(7) { "Day $it: 11 AM-9 PM" }), closed, now)
        assertFalse(live.permanentlyClosed)
        val back = PlaceFallbackMerge.reclaim(silent, PlaceDetails(statusText = "Open"))
        assertFalse(back.permanentlyClosed)
    }

    @Test fun `photos stand in only when Google is off`() {
        val fb = coop()
        val withGoogle = PlaceFallbackMerge.apply(Fixtures.coop, fb, now)
        assertTrue(withGoogle.photoUrls.isEmpty())
        val noGoogle = PlaceFallbackMerge.apply(Fixtures.coop, fb, now, withMedia = true)
        assertTrue(noGoogle.photoUrls.isNotEmpty())
        assertEquals(fb.photoUrls!!.source.label, noGoogle.fallbackSources["photoUrls"])
        val kept = PlaceFallbackMerge.apply(Fixtures.coop.copy(photoUrls = listOf("https://x/y.jpg")), fb, now, withMedia = true)
        assertEquals(listOf("https://x/y.jpg"), kept.photoUrls)
    }

    @Test fun `the gate refuses offline, low data, dropped pins and bare addresses and allows listings in no Google mode`() {
        val listing = Fixtures.coop.copy(category = "Grocery store")
        assertTrue(FallbackGate.allowed(offline = false, lowData = false, place = listing))
        assertFalse(FallbackGate.allowed(offline = true, lowData = false, place = listing))
        assertFalse(FallbackGate.allowed(offline = false, lowData = true, place = listing))
        assertFalse(FallbackGate.allowed(offline = false, lowData = false, place = listing.copy(id = "pin:1")))
        assertFalse(FallbackGate.allowed(offline = false, lowData = false, place = Fixtures.coop)) // no listing sign
        assertTrue(FallbackGate.allowed(offline = false, lowData = false, place = Fixtures.coop.copy(featureId = "0x1:0x2")))
        assertFalse(FallbackGate.allowed(offline = false, lowData = false, place = listing.copy(name = " ")))
    }

    @Test fun `a one line Google hours list is kept, closure is order independent and exclusive`() {
        val google = Fixtures.redrum.copy(hours = listOf("Open 24 hours"))
        val closed = FallbackDetails(confidence = CONF,
            hours = Sourced(listOf("Mon: 9-5", "Tue: 9-5"), PlaceDataSource.BING),
            permanentlyClosedBy = PlaceDataSource.BING,
        )
        val first = PlaceFallbackMerge.apply(google, closed, now)
        assertEquals(listOf("Mon: 9-5", "Tue: 9-5"), first.hours)
        assertFalse(first.permanentlyClosed) // Google had hours of its own, so no closure whichever answer came first
        val blank = PlaceFallbackMerge.apply(google, FallbackDetails(confidence = CONF, hours = Sourced(emptyList(), PlaceDataSource.BING), permanentlyClosedBy = PlaceDataSource.BING), now)
        assertEquals(google.hours, blank.hours)
        assertFalse(blank.permanentlyClosed)
        val swap = PlaceFallbackMerge.apply(
            PlaceFallbackMerge.apply(Fixtures.redrum, FallbackDetails(confidence = CONF, permanentlyClosedBy = PlaceDataSource.BING), now),
            FallbackDetails(confidence = CONF, temporarilyClosedBy = PlaceDataSource.APPLE), now,
        )
        assertTrue(swap.temporarilyClosed)
        assertFalse(swap.permanentlyClosed)
        val reclaimed = PlaceFallbackMerge.reclaim(PlaceFallbackMerge.apply(Fixtures.redrum, FallbackDetails(confidence = CONF, permanentlyClosedBy = PlaceDataSource.BING), now), PlaceDetails(openNow = true))
        assertFalse(reclaimed.permanentlyClosed)
    }

    @Test fun `a second fallback rating without a count does not keep the first count`() {
        val a = PlaceFallbackMerge.apply(Fixtures.coop, FallbackDetails(confidence = CONF, rating = Sourced(RatingInfo(4.2, 85, null, true), PlaceDataSource.APPLE)), now)
        val b = PlaceFallbackMerge.apply(a, FallbackDetails(confidence = CONF, rating = Sourced(RatingInfo(3.9, null, null, true), PlaceDataSource.BING)), now)
        assertEquals(3.9, b.rating!!, 0.0)
        assertNull(b.reviewCount)
    }

    private val CONF = mapOf(PlaceDataSource.BING to 1.0, PlaceDataSource.APPLE to 1.0)
}
