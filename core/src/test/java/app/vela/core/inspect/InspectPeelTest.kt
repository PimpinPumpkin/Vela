package app.vela.core.inspect

import app.vela.core.safety.SafetyFetcher
import app.vela.core.safety.SafetyHttp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * sp-cafood-1203 part B: the Region of Peel inspection portal (Mississauga, Brampton, Caledon), a Hedgehog product whose list rows carry the
 * result word as the alt text of an image. The fixture is the portal's own list layout (fetched live 2026-12-03) with invented business names.
 */
class InspectPeelTest {
    private val table = javaClass.getResource("/inspect/hh_ca-on-peel_table.html")!!.readText()
    private val def = HedgehogSites.all.first { it.id == "ca-on-peel" }

    /** The disclaimer page until the Accept button is posted, then the list. */
    private class Portal(val list: String) : InspectionHttp, InspectionForm {
        val gets = ArrayList<String>()
        val posts = ArrayList<String>()
        private var accepted = false
        override suspend fun get(url: String): String? {
            gets.add(url)
            return if (accepted) list else "<form action=\"/Portal/?returnUrl=%2FPortal%2FFood\" method=\"post\"><input value=\"Accept\" name=\"AcceptDisclaimerButton\" /></form>"
        }
        override suspend fun post(url: String, body: String, contentType: String): String? { posts.add("$url $body"); accepted = true; return "" }
    }

    private fun source(p: Portal = Portal(table)) = HedgehogSource(def, p)

    @Test fun theListRowsAreReadWithTheirResultWords() {
        val rows = source().listRows(table)
        assertEquals(4, rows.size)
        assertEquals(listOf("Pass", "Conditional Pass", "Closed", "Unrated"), rows.map { it.result })
        assertEquals("Harrow Lantern Bistro", rows[0].name)
        assertEquals("1420 Mid-Way Blvd Mississauga ON L5T 2S4", rows[0].address)
        assertEquals("2026-01-13", rows[0].date)
        assertEquals("/Portal/Facility/Details/11111111-aaaa-4aaa-8aaa-000000000001", rows[0].href)
    }

    @Test fun aMississaugaBistroShowsItsPass() = runBlocking {
        val p = Portal(table)
        val r = source(p).lookup("Harrow Lantern Bistro", "1420 Mid-Way Blvd, Mississauga, ON L5T 2S4", 43.6, -79.65)
        assertNotNull(r)
        r!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Passed inspection", r.headline)
        assertEquals("Pass", r.statusText)
        assertEquals("2026-01-13", r.lastDate)
        assertEquals("RESULT", r.kind)
        assertEquals("Region of Peel Public Health", r.authority)
        assertEquals("https://rmop.hedgerowsoftware.com/Portal/Facility/Details/11111111-aaaa-4aaa-8aaa-000000000001", r.sourceUrl)
        // the disclaimer: the search, the Accept post (the button's own value), the search again; nothing else
        assertEquals(listOf("https://rmop.hedgerowsoftware.com/Portal/?returnUrl=%2FPortal%2FFood AcceptDisclaimerButton=Accept"), p.posts)
        assertEquals(2, p.gets.size)
        assertEquals("https://rmop.hedgerowsoftware.com/Portal/Food/Table?searchText=lantern%201420", p.gets[0])
    }

    @Test fun theSameNameInBramptonIsTheOtherBranchWithItsConditionalPass() = runBlocking {
        val r = source().lookup("Harrow Lantern Bistro", "10010 McLaughlin Rd N, Brampton, ON L7A 2X6", 43.73, -79.76)
        assertNotNull(r)
        assertEquals(InspectionStatus.CONDITIONAL, r!!.status)
        assertEquals("Conditional pass", r.headline)
        assertEquals("2025-08-22", r.lastDate)
    }

    @Test fun aClosureIsClosedAndAnUnknownWordIsNoResult() = runBlocking {
        val closed = source().lookup("Winsome Crumb Bakery", "3 Example Lane, Brampton, ON L6X 0B3", 43.73, -79.76)
        assertEquals(InspectionStatus.CLOSED, closed!!.status)
        assertEquals("Closed by inspector", closed.headline)
        assertNull(source().lookup("Fennel Quarry Kitchen", "9555 Mississauga Rd, Brampton, ON L6X 0B3", 43.7, -79.8))
    }

    @Test fun nameOnlyOrAddressOnlyIsNotAMatch() = runBlocking {
        // the listed name, another street and no coordinates in the list
        assertNull(source().lookup("Harrow Lantern Bistro", "77 Unlisted Ave, Brampton, ON", 43.73, -79.76))
        // the listed street and number, another business
        assertNull(source().lookup("Quincy Marrow Deli", "1420 Mid-Way Blvd, Mississauga, ON L5T 2S4", 43.6, -79.65))
    }

    @Test fun aNameWithNoSearchableWordAsksNothing() = runBlocking {
        val p = Portal(table)
        assertNull(source(p).lookup("A B", "1420 Mid-Way Blvd, Mississauga, ON", 43.6, -79.65))
        assertTrue(p.gets.isEmpty())
    }

    @Test fun theSaskatchewanDisclaimerBodyIsUnchanged() {
        val sk = HedgehogSites.all.first { it.id == "ca-sk-insite" }
        assertFalse(sk.listed)
        assertTrue(def.listed)
    }

    @Test fun coverageIsThePeelAreaOnly() {
        val s = source()
        assertTrue(s.covers(43.589, -79.644, null)) // Mississauga
        assertTrue(s.covers(43.731, -79.762, null)) // Brampton
        assertTrue(s.covers(43.867, -79.867, null)) // Caledon
        assertFalse(s.covers(45.42, -75.69, null))
        assertFalse(s.covers(52.13, -106.67, null))
        assertFalse(s.covers(43.30, -79.80, null)) // Burlington
    }

    @Test fun thePeelPortalAnswersBeforeTheCityAggregatorAndTheAggregatorStaysWhenItMisses() = runBlocking {
        val ids = FoodInspections.all(SafetyFetcher(SafetyHttp { _, _, _ -> null }), OkInspectionHttp()).map { it.id }
        assertTrue(ids.indexOf("ca-on-peel") in 0 until ids.indexOf("passorfail"))
        // the catalog stops at the first source that answers: the aggregator is never asked for a place the portal found
        var aggregatorAsked = false
        val aggregator = object : FoodInspectionSource {
            override val id = "passorfail"
            override fun covers(lat: Double, lng: Double, country: String?) = true
            override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
                aggregatorAsked = true
                return InspectionRecord("Aggregator row", null, "x", "x", null, "2020-01-01", emptyList(), null)
            }
        }
        val found = FoodInspections(listOf(source(), aggregator), InspectionCache(null)).lookup("Harrow Lantern Bistro", "1420 Mid-Way Blvd, Mississauga, ON L5T 2S4", 43.6, -79.65)
        assertEquals("Region of Peel Public Health", found!!.authority)
        assertFalse(aggregatorAsked)
        val missed = FoodInspections(listOf(source(), aggregator), InspectionCache(null)).lookup("Quincy Marrow Deli", "5 Nowhere Rd, Mississauga, ON", 43.6, -79.65)
        assertEquals("Aggregator row", missed!!.authority)
    }
}
