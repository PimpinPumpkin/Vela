package app.vela.core.inspect

import app.vela.core.safety.SafetyFetcher
import app.vela.core.safety.SafetyHttp
import app.vela.core.safety.SafetyReply
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The newest inspection must win, and a lookup that never runs must say why. */
class InspectAuditFixesTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()

    @Test fun chicagoShowsTheNewestVisitEvenWhenAnOlderLicenseHoldsOldRows() = runBlocking {
        val urls = ArrayList<String>()
        val http = SafetyHttp { url, _, _ ->
            urls.add(url)
            SafetyReply(200, if (urls.size == 1) text("chicago_two_licenses_premises.json") else text("chicago_two_licenses_history.json"))
        }
        val r = ChicagoSource(SafetyFetcher(http)).lookup("Example Diner", "100 W Example St, Chicago, IL 60603", 41.883, -87.632)
        assertNotNull(r)
        assertEquals("2026-10-14", r!!.lastDate)
        assertEquals("Passed inspection", r.headline)
        assertEquals(2, urls.size)
        val q = java.net.URLDecoder.decode(urls[1], "UTF-8")
        assertTrue(q, "license_ in ('1111111','2222222')" in q)
        assertTrue(q, "\$order=inspection_date DESC" in q && "\$limit=15" in q)
        assertEquals(listOf("2026-10-14", "2025-09-02", "2019-05-20", "2014-09-16"), r.history.map { it.date })
    }

    @Test fun anotherBusinessAtTheNextDoorIsNotAddedToTheLicenses() {
        val s = ChicagoSource(SafetyFetcher(SafetyHttp { _, _, _ -> null }))
        val all = s.premises(kotlinx.serialization.json.Json.parseToJsonElement(text("chicago_two_licenses_premises.json")))
        val p = all.first { it.key == "1111111" }
        assertEquals(listOf("1111111", "2222222"), s.licenses(p, all))
    }

    @Test fun everyFeedAsksForTheNewestFirst() {
        // one table: feed kind, explicit newest-first order in its first request, yes or no
        val exempt = emptySet<String>()
        for (a in InspectionAuthorities.all) {
            if (a.cols.date.isEmpty() || a.id in exempt) continue
            val s = GenericInspectionSource(a, InspectionHttp { null })
            val lat = a.boxes[0][0] + 0.01
            val lng = a.boxes[0][1] + 0.01
            val url = java.net.URLDecoder.decode(s.queryUrl("Example Cafe", "10 Main St", lat, lng) ?: continue, "UTF-8")
            if (a.kind == "arcgis" && a.geo == null && a.nameCol == null && !a.order) continue // premises layer without dates (two-step feeds)
            assertTrue("${a.id} $url", Regex("(?i)(order by|orderByFields=|order_by=|\\\$order=|sort=).*(desc)").containsMatchIn(url))
        }
    }

    @Test fun everySkippedLookupHasAReason() {
        assertEquals("setting off", InspectionFoodPlace.skipReason(false, false, false, false, true))
        assertEquals("offline", InspectionFoodPlace.skipReason(true, true, false, false, true))
        assertEquals("low data", InspectionFoodPlace.skipReason(true, false, true, false, true))
        assertEquals("not a place (pin)", InspectionFoodPlace.skipReason(true, false, false, true, true))
        assertEquals("not a food place", InspectionFoodPlace.skipReason(true, false, false, false, false))
        assertNull(InspectionFoodPlace.skipReason(true, false, false, false, true))
    }

    @Test fun aThaiRestaurantInDowntownTorontoIsAskedOfTheTorontoFeed() {
        assertTrue(InspectionFoodPlace.isFoodPlace(listOf("Thai restaurant"), null))
        assertTrue(InspectionFoodPlace.isFoodPlace(listOf("Restaurant"), "SearchResult.TYPE_RESTAURANT"))
        assertTrue(TorontoSource(SafetyFetcher(SafetyHttp { _, _, _ -> null })).covers(43.6477, -79.3893, null))
        assertFalse(TorontoSource(SafetyFetcher(SafetyHttp { _, _, _ -> null })).covers(45.42, -75.69, null))
    }
}
