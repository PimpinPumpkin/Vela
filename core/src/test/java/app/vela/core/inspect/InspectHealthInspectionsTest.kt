package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Philadelphia and Washington DC on the healthinspections.us family (us-pa-philadelphia, us-dc-health, sp-us2-1203). Neither city publishes a grade, so every row is neutral.
 * The fixtures are trimmed copies of the sites' reply shapes with invented business names, real street names of Philadelphia and Washington DC, and the private fields
 * (telephone, e-mail, license holder, inspector) present on purpose. No network: the transport is a fake that counts requests.
 */
class InspectHealthInspectionsTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private val phlSearch = text("us2_phl_search.html")
    private val phlEstab = text("us2_phl_estab.html")
    private val dcSearch = text("us2_dc_search.html")
    private val today = { LocalDate.of(2026, 12, 3) }

    private class Fake(val replies: (String) -> String?, val posts: (String) -> String? = { null }) : InspectionHttp, InspectionForm {
        val gets = ArrayList<String>()
        val bodies = ArrayList<String>()
        override suspend fun get(url: String): String? { gets.add(url); return replies(url) }
        override suspend fun post(url: String, body: String, contentType: String): String? = null
        override suspend fun postLarge(url: String, body: String, contentType: String, maxBytes: Long): String? {
            bodies.add(java.net.URLDecoder.decode(body, "UTF-8"))
            return posts(java.net.URLDecoder.decode(body, "UTF-8"))
        }
    }

    private fun phl(f: Fake) = HealthInspectionsSource(HiSites.all.first { it.id == "us-pa-philadelphia" }, f, today)
    private fun dc(f: Fake) = HealthInspectionsSource(HiSites.all.first { it.id == "us-dc-health" }, f, today)
    private fun phlFake() = Fake({ u -> if ("search.cfm" in u) phlSearch else if ("estab.cfm" in u) phlEstab else null })
    private fun dcFake(posts: (String) -> String? = { dcSearch }) = Fake({ u ->
        when {
            "inspectionID=9000003" in u -> text("us2_dc_report_followup.html")
            "inspectionID=9000002" in u -> text("us2_dc_report_routine.html")
            "inspectionID=9000010" in u -> text("us2_dc_report_zero.html")
            else -> null
        }
    }, posts)

    @Test fun philadelphiaShowsTheViolationCountWithThreeLinesAndAtMostThreeRequests() {
        val f = phlFake()
        val r = runBlocking { phl(f).lookup("Brick Lane Pizza", "1800 Walnut St, Philadelphia, PA 19103", 39.95, -75.17) }!!
        assertNull(r.status)
        assertEquals("COUNT", r.kind)
        assertEquals("4 violations", r.headline)
        assertEquals("2026-09-23", r.lastDate)
        assertEquals("Philadelphia Department of Public Health", r.authority)
        assertEquals(listOf("2026-09-23", "2026-08-12", "2025-08-22"), r.history.map { it.date })
        val newest = r.history[0]
        assertEquals(4, newest.violations)
        assertEquals(
            "4 violations: (35) Numerous containers of food were not properly labeled in the refrigerator.; (39) Moist wiping cloths observed lying on the counter and not stored in sanitizing solution.; " +
                "(45) Cutting boards observed with deep scratches. - Crates were used to support beverages in the storage.; and 1 more",
            newest.result,
        )
        assertEquals("1 violation", r.history[1].result)
        assertEquals("No violations", r.history[2].result)
        assertNull(newest.status)
        // the list search (name word plus street word), then the facility page: two requests
        assertEquals(2, f.gets.size)
        assertEquals(
            "https://philadelphia-pa.healthinspections.us/philadelphia/search.cfm?1=1&kw1=brick&rel1=F.organization_facility&kw2=walnut&rel2=F.address_full_facility", f.gets[0],
        )
        assertEquals("https://philadelphia-pa.healthinspections.us/philadelphia/estab.cfm?facilityID=11111111-AAAA-4BBB-8CCC-000000000001", f.gets[1])
    }

    @Test fun philadelphiaMatchesOnNamePlusAddressAndNotOnASiblingOrANameAlone() {
        val f = phlFake()
        // another branch of the same name on another street
        val other = runBlocking { phl(f).lookup("Brick Lane Pizza", "4200 Main St, Philadelphia, PA 19127", 40.02, -75.22) }
        assertNotNull(other)
        assertTrue(f.gets.last(), "facilityID=11111111-AAAA-4BBB-8CCC-000000000003" in f.gets.last())
        // same street, a name that is not listed
        assertNull(runBlocking { phl(phlFake()).lookup("Locust Street Bakery", "1805 Walnut St, Philadelphia, PA 19103", 39.95, -75.17) })
        // the right name at an address the list does not hold
        assertNull(runBlocking { phl(phlFake()).lookup("Brick Lane Pizza", "9900 Walnut St, Philadelphia, PA 19103", 39.95, -75.17) })
        // a name alone asks nothing
        val none = phlFake()
        assertNull(runBlocking { phl(none).lookup("Brick Lane Pizza", null, 39.95, -75.17) })
        assertTrue(none.gets.isEmpty())
        // an ampersand in a listed name is decoded
        assertEquals("Rittenhouse Noodle Bar & Grill", phl(phlFake()).phlPlaces(phlSearch)[1].name)
    }

    @Test fun washingtonShowsTheTypeAndPriorityCountOfTheNewestVisitsInThreeRequests() {
        val f = dcFake()
        val r = runBlocking { dc(f).lookup("Eastern Market Dumplings", "415 8th St SE, Washington, DC 20003", 38.8826, -76.9960) }!!
        assertNull(r.status)
        assertEquals("COUNT", r.kind)
        assertEquals("Follow-up inspection: 1 priority violation", r.headline)
        assertEquals("2026-07-15", r.lastDate)
        assertEquals(listOf("2026-07-15", "2026-06-30", "2025-04-07"), r.history.map { it.date })
        assertEquals("Routine inspection: 1 priority violation", r.history[1].result)
        // the report of the older complaint visit is not fetched (the third request went to the last routine)
        assertEquals("Complaint inspection", r.history[2].result)
        // priority foundation and core counts (3 and 5 in the report) are not shown
        assertFalse(r.history.any { it.result.contains("foundation", true) || it.result.contains("core", true) })
        assertEquals(1, f.bodies.size)
        assertEquals(2, f.gets.size)
        assertTrue(f.bodies[0], "a=Inspections&inputEstabName=Eastern Market Dumplings&" in f.bodies[0])
        assertTrue(f.bodies[0], "startDate=12/03/2023&endDate=12/03/2026" in f.bodies[0])
        assertEquals("https://dc.healthinspections.us/lib/mod/inspection/paper/_paper_food_inspection_report.cfm?inspectionID=9000003&wguid=1367&wgunm=sysact&wgdmn=431", f.gets[0])
    }

    @Test fun washingtonAsksTheLongestNameWordWhenTheFullNameFindsNothingAndZeroIsSaid() {
        val f = dcFake { body -> if ("inputEstabName=Union Station Noodle House&" in body) "<html>no results</html>" else dcSearch }
        val r = runBlocking { dc(f).lookup("Union Station Noodle House", "50 Massachusetts Ave NE, Washington, DC 20002", 38.897, -77.006) }!!
        assertEquals(2, f.bodies.size)
        assertTrue(f.bodies[1], "inputEstabName=station&" in f.bodies[1] || "inputEstabName=noodle&" in f.bodies[1])
        assertEquals("Routine inspection: no priority violations", r.headline)
        assertEquals(1, f.gets.size) // two searches and one report
    }

    @Test fun washingtonNonMatches() {
        assertNull(runBlocking { dc(dcFake()).lookup("Capitol Hill Bakery", "415 8th St SE, Washington, DC 20003", 38.88, -76.99) }) // same street, another name
        assertNull(runBlocking { dc(dcFake()).lookup("Eastern Market Dumplings", "999 8th St SE, Washington, DC 20003", 38.88, -76.99) }) // another address
        val f = dcFake()
        assertNull(runBlocking { dc(f).lookup("Eastern Market Dumplings", null, 38.88, -76.99) }) // a name alone
        assertTrue(f.bodies.isEmpty())
    }

    @Test fun coverageIsEachCitysOwnOutline() {
        val d = dc(dcFake())
        assertTrue(d.covers(38.8899, -77.0091, null)) // the Capitol
        assertTrue(d.covers(38.9076, -77.0723, null)) // Georgetown
        assertTrue(d.covers(38.9757, -77.0178, null)) // Takoma, DC side
        assertFalse(d.covers(38.8903, -77.0843, null)) // Arlington
        assertFalse(d.covers(38.8960, -77.0716, null)) // Rosslyn
        assertFalse(d.covers(38.9907, -77.0261, null)) // Silver Spring
        assertFalse(d.covers(38.8048, -77.0469, null)) // Alexandria
        assertFalse(d.covers(38.9807, -77.1000, null)) // Bethesda
        val p = phl(phlFake())
        assertTrue(p.covers(39.9526, -75.1652, null)) // City Hall
        assertTrue(p.covers(40.0379, -75.1180, null)) // the Northeast
        assertFalse(p.covers(39.9259, -75.1196, null)) // Camden
        assertFalse(p.covers(40.0900, -75.3800, null)) // King of Prussia
        assertFalse(p.covers(39.7391, -75.5398, null)) // Wilmington
    }

    @Test fun telephonesEmailsLicenseHoldersAndInspectorsAreNeverReadKeptOrShown() {
        for (c in listOf(HealthInspectionsSource.Place::class.java, HealthInspectionsSource.Visit::class.java)) {
            assertFalse(c.simpleName, c.declaredFields.any { f -> listOf("owner", "phone", "email", "mail", "holder", "inspector", "contact").any { it in f.name.lowercase() } })
        }
        val r = runBlocking { dc(dcFake()).lookup("Eastern Market Dumplings", "415 8th St SE, Washington, DC 20003", 38.8826, -76.9960) }!!
        for (secret in listOf("555-0100", "example.invalid", "INVENTED HOLDINGS", "INVENTED INSPECTOR")) assertFalse(secret, r.toString().contains(secret))
    }

    @Test fun aFailureIsAnErrorAndAnEmptyAnswerIsAMiss() {
        try { runBlocking { phl(Fake({ throw InspectionFetchException("http 503") })).lookup("Brick Lane Pizza", "1800 Walnut St, Philadelphia, PA 19103", 39.95, -75.17) }; throw AssertionError("expected a failure") } catch (e: InspectionFetchException) { /* not cached */ }
        assertNull(runBlocking { phl(Fake({ null })).lookup("Brick Lane Pizza", "1800 Walnut St, Philadelphia, PA 19103", 39.95, -75.17) })
        // a facility with no dated inspection shows nothing
        assertNull(runBlocking { phl(Fake({ u -> if ("search.cfm" in u) phlSearch else "<html>nothing</html>" })).lookup("Brick Lane Pizza", "1800 Walnut St, Philadelphia, PA 19103", 39.95, -75.17) })
    }
}
