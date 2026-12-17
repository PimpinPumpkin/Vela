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
 * sp-cafood-1203 part C: the province-wide Alberta Health Services portal (grid search, history, violations). Fixtures are the portal's own reply
 * shapes (fetched live 2026-12-03) cut to a few rows with invented business names; the Red Deer row's address is written by hand.
 */
class InspectAhsTest {
    private fun text(n: String) = javaClass.getResource("/inspect/$n")!!.readText()

    private class Portal(
        val grid: String, val history: String, val violations: String, val page: String, val token: String,
        val refuseFirstGrid: Boolean = false,
    ) : InspectionHttp, InspectionForm {
        val log = ArrayList<String>()
        val headers = ArrayList<Map<String, String>>()
        val searches = ArrayList<String>()
        private var grids = 0
        override suspend fun get(url: String): String? {
            log.add(url.substringAfter(".com"))
            return when {
                "/inspections/all/" in url -> page
                "/_layout/tokenhtml" in url -> token
                "/getlast3yearsinspectionsbyfacilityid/" in url -> history
                "/getviolationsandcommentsbyinspectionid/" in url -> violations
                else -> null
            }
        }
        override suspend fun post(url: String, body: String, contentType: String): String? = null
        override suspend fun postWith(url: String, body: String, contentType: String, headers: Map<String, String>, maxBytes: Long): String? {
            log.add("POST " + url.substringAfter(".com"))
            this.headers.add(headers)
            searches.add(Regex("\"search\":\"([^\"]*)\"").find(body)!!.groupValues[1])
            return if (refuseFirstGrid && grids++ == 0) "" else grid
        }
    }

    private fun portal(history: String = text("ahs_history.json"), refuse: Boolean = false) =
        Portal(text("ahs_grid.json"), history, text("ahs_violations.json"), text("ahs_list.html"), text("ahs_token.html"), refuse)

    private val edmonton = 53.5 to -113.5
    private val juniper = "5204 23 Avenue NW, Edmonton, AB T6L 6Y7"

    @Test fun anEdmontonCafeIsFoundByPostalCodeWithItsViolationText() = runBlocking {
        val p = portal()
        val r = AhsSource(p).lookup("Juniper Wren Cafe", juniper, edmonton.first, edmonton.second)
        assertNotNull(r)
        r!!
        assertEquals("Alberta Health Services, Environmental Public Health", r.authority)
        assertEquals("Violation(s) Cited, Violation(s) Corrected", r.headline)
        assertNull(r.status) // the wording has no unambiguous level
        assertEquals("COUNT", r.kind)
        assertEquals("2026-11-30", r.lastDate)
        assertEquals(listOf("2026-11-30", "2026-01-13", "2024-07-05"), r.history.map { it.date })
        assertEquals(2, r.history[0].violations)
        assertTrue(r.history[0].result, r.history[0].result.contains("Critical: The hand sink at the drive through was missing paper towels."))
        assertTrue(r.history[0].result, r.history[0].result.contains("Is the facility maintained in a state of good repair?"))
        assertEquals(InspectionStatus.PASS, r.history[2].status)
        assertEquals("https://ephisahs.microsoftcrmportals.com/facilitydetails/?id=aaaaaaaa-0000-4000-8000-000000000001", r.sourceUrl)
        // the first place of a session: page, token, search, history, violations
        assertEquals(5, p.log.size)
        assertEquals(listOf("T6L 6Y7"), p.searches)
        assertEquals("tok-abc_123", p.headers[0]["__RequestVerificationToken"])
    }

    @Test fun theSessionIsKeptAndALaterPlaceCostsThreeRequests() = runBlocking {
        val p = portal()
        val s = AhsSource(p)
        assertNotNull(s.lookup("Juniper Wren Cafe", juniper, edmonton.first, edmonton.second))
        val before = p.log.size
        val r = s.lookup("Birchwood Noodle Bar", "4912 50 Street, Red Deer, AB T4N 1X8", 52.27, -113.81)
        assertNotNull(r)
        assertEquals(3, p.log.size - before)
        assertEquals("T4N 1X8", p.searches.last())
        assertTrue(r!!.sourceUrl!!.endsWith("000000000004"))
    }

    @Test fun aPlaceWithoutAPostalCodeIsSearchedByTheFirstTwoNameWords() = runBlocking {
        val p = portal()
        AhsSource(p).lookup("Juniper Wren Cafe - Southgate", "5204 23 Avenue NW, Edmonton, AB", edmonton.first, edmonton.second)
        assertEquals(listOf("juniper wren"), p.searches)
    }

    @Test fun theSameNameOnAnotherStreetIsTheOtherBranch() = runBlocking {
        val r = AhsSource(portal()).lookup("Juniper Wren Cafe", "9841 Winterburn Road NW, Edmonton, AB T5T 5X9", 53.5, -113.6)
        assertTrue(r!!.sourceUrl!!.endsWith("000000000002"))
    }

    @Test fun nameOnlyStreetOnlyAndNonFoodFacilitiesAreNotMatched() = runBlocking {
        val s = AhsSource(portal())
        assertNull(s.lookup("Juniper Wren Cafe", "77 Unlisted Road, Edmonton, AB T6L 6Y7", 53.5, -113.5))
        assertNull(s.lookup("Quill Marrow Deli", "5228 23 Avenue NW, Edmonton, AB T6L 6Y7", 53.5, -113.5))
        assertNull(s.lookup("Quiet Water Pool", "5210 23 Avenue NW, Edmonton, AB T6L 6Y7", 53.5, -113.5))
    }

    @Test fun aNewestVisitWithNoActionRequiredPassesAndAsksNoViolations() = runBlocking {
        val only = """{"results":[{"inspectionid":"b1","inspectiondateorder":"20260601","inspectiondate":"Jun 01, 2026","inspectiontype":"Monitoring Inspection","actiontaken":"No Action Required"}]}"""
        val p = portal(history = only)
        val r = AhsSource(p).lookup("Copper Lantern Grill", "5228 23 Avenue NW, Edmonton, AB T6L 6Y7", 53.5, -113.5)
        assertEquals(InspectionStatus.PASS, r!!.status)
        assertEquals("RESULT", r.kind)
        assertEquals("No Action Required", r.headline)
        assertEquals(4, p.log.size)
        assertFalse(p.log.any { "violations" in it })
    }

    @Test fun actionWordsMapOnlyWhereTheyAreUnambiguous() {
        val s = AhsSource(InspectionHttp { null })
        assertEquals(InspectionStatus.PASS, s.level("No Action Required"))
        assertEquals(InspectionStatus.CLOSED, s.level("Facility Closure"))
        assertEquals(InspectionStatus.FAIL, s.level("Order Issued"))
        assertNull(s.level("Follow-up Required"))
        assertNull(s.level("Violation(s) Cited"))
    }

    @Test fun aRefusedGridMakesTheSessionOnceMoreThenFailsClean() = runBlocking {
        val p = portal(refuse = true)
        assertNotNull(AhsSource(p).lookup("Juniper Wren Cafe", juniper, edmonton.first, edmonton.second))
        assertEquals(2, p.log.count { "/inspections/all/" in it })
        val dead = Portal("", "", "", text("ahs_list.html"), text("ahs_token.html"))
        var failed = false
        try { AhsSource(dead).lookup("Juniper Wren Cafe", juniper, edmonton.first, edmonton.second) } catch (e: InspectionFetchException) { failed = true }
        assertTrue(failed)
    }

    @Test fun anAddressInAnotherProvinceAsksNothing() = runBlocking {
        val p = portal()
        assertNull(AhsSource(p).lookup("Juniper Wren Cafe", "5204 Main St, Vancouver, BC V6B 1A1", edmonton.first, edmonton.second))
        assertTrue(p.log.isEmpty())
    }

    @Test fun coverageIsTheProvinceInsideCanada() {
        val s = AhsSource(InspectionHttp { null })
        assertTrue(s.covers(53.55, -113.49, null))
        assertTrue(s.covers(52.27, -113.81, null))
        assertTrue(s.covers(51.18, -115.57, null)) // in the Rockies, inside
        assertFalse(s.covers(49.5, -115.8, null)) // across the border line in British Columbia
        assertFalse(s.covers(49.28, -123.12, null))
        assertFalse(s.covers(48.5, -112.0, null)) // Montana
        assertFalse(s.covers(52.13, -106.67, null)) // east of the province
    }

    @Test fun theProvincePortalAnswersBeforeTheCityAggregatorAndTheAggregatorStaysOnAMiss() = runBlocking {
        val ids = FoodInspections.all(SafetyFetcher(SafetyHttp { _, _, _ -> null }), OkInspectionHttp()).map { it.id }
        assertTrue(ids.indexOf("ca-ab-ahs") in 0 until ids.indexOf("passorfail"))
        var asked = false
        val aggregator = object : FoodInspectionSource {
            override val id = "passorfail"
            override fun covers(lat: Double, lng: Double, country: String?) = true
            override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
                asked = true
                return InspectionRecord("Aggregator row", null, "x", "x", null, "2020-01-01", emptyList(), null)
            }
        }
        val hit = FoodInspections(listOf(AhsSource(portal()), aggregator), InspectionCache(null)).lookup("Juniper Wren Cafe", juniper, 53.5, -113.5)
        assertEquals("Alberta Health Services, Environmental Public Health", hit!!.authority)
        assertFalse(asked)
        val miss = FoodInspections(listOf(AhsSource(portal()), aggregator), InspectionCache(null)).lookup("Quill Marrow Deli", "5228 23 Avenue NW, Edmonton, AB T6L 6Y7", 53.5, -113.5)
        assertEquals("Aggregator row", miss!!.authority)
    }
}
