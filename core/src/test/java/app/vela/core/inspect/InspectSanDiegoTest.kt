package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * San Diego County SD Food Info (us-ca-sandiego, sp-usau-1203). The fixture is a trimmed copy of the reply's shape: invented business names, real
 * downtown street names (Broadway, 4th Avenue, 5th Avenue, Laurel Street). No network: the transport is a fake that counts its requests.
 */
class InspectSanDiegoTest {
    private val body = javaClass.getResource("/inspect/usau_sd.json")!!.readText()

    private class Fake(val reply: String?) : InspectionHttp, InspectionForm {
        val gets = ArrayList<String>()
        val posts = ArrayList<Triple<String, String, String>>()
        val large = ArrayList<Long>()
        override suspend fun get(url: String): String? { gets.add(url); return null }
        override suspend fun post(url: String, body: String, contentType: String): String? = postLarge(url, body, contentType, 0)
        override suspend fun postLarge(url: String, body: String, contentType: String, maxBytes: Long): String? { posts.add(Triple(url, body, contentType)); large.add(maxBytes); return reply }
    }

    private val http = Fake(body)
    private val sd = SanDiegoSource(http)
    private fun ask(name: String, addr: String?, lat: Double = 32.7154, lng: Double = -117.1608) = runBlocking { sd.lookup(name, addr, lat, lng) }

    @Test fun parsesEveryFacilityThatHasAResultAndNothingElse() {
        val list = sd.parse(body)
        // seven listed: one has only a "No Access" visit, one has no inspections at all
        assertEquals(listOf("COBALT HARBOR GRILL", "SUNSET TIDE PIZZA", "PALM COURT MARKET", "HARBOR LINE DELI", "REOPENED TACO SHOP"), list.map { it.first.name })
        val p = list.first().first
        assertEquals("9001", p.key)
        assertEquals(32.7154694, p.lat, 1e-9)
        assertEquals(-117.1607787, p.lng, 1e-9)
        assertEquals("411 BROADWAY, SAN DIEGO, CA 92101", p.address)
    }

    @Test fun theRowIsTheGradePlusTheScoreAndThreeViolationsMajorFirst() {
        val r = ask("Cobalt Harbor Grill", "411 Broadway, San Diego, CA 92101")!!
        assertEquals("Grade A, score 91", r.headline)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("A", r.grade)
        assertEquals("2026-08-11", r.lastDate)
        assertEquals("RESULT", r.kind)
        assertEquals("https://www.sdfoodinfo.org/", r.sourceUrl)
        assertEquals("County of San Diego, Department of Environmental Health and Quality (SD Food Info)", r.authority)
        assertEquals(
            InspectionEntry("2026-08-11", "Grade A, score 91: Major: Vermin; Proper Handwashing Facilities; Holding Temperatures; and 1 more", InspectionStatus.PASS, 4),
            r.history[0],
        )
        // a re-inspection with score 0 and no grade is no result; the day's grade comes before the approval to reopen, which comes before the closure it lifts
        assertEquals(
            listOf("2026-08-11", "2026-05-23", "2026-05-23", "2026-05-22"),
            r.history.map { it.date },
        )
        assertEquals(listOf("Grade A, score 99", "Approved to reopen", "Ordered closed"), r.history.drop(1).map { it.result })
        assertEquals(InspectionStatus.CLOSED, r.history[3].status)
        assertNull(r.history[2].status)
    }

    @Test fun levelsAreAPassBConditionalCFail() {
        val b = ask("Sunset Tide Pizza", "933 4th Ave, San Diego, CA 92101")!!
        assertEquals("Grade B, score 85", b.headline)
        assertEquals(InspectionStatus.CONDITIONAL, b.status)
        assertEquals(InspectionStatus.FAIL, b.history[1].status)
        assertEquals("Grade C, score 72", b.history[1].result)
        assertEquals(InspectionStatus.PASS, SanDiegoSource.level("A"))
        assertEquals(InspectionStatus.CONDITIONAL, SanDiegoSource.level("B"))
        assertEquals(InspectionStatus.FAIL, SanDiegoSource.level("C"))
        assertNull(SanDiegoSource.level("D"))
    }

    @Test fun aScoreWithNoGradeIsNeutralAndAClosureIsClosed() {
        val m = ask("Palm Court Market", "415 Laurel St, San Diego, CA 92101")!!
        assertEquals("Inspection score 100 of 100", m.headline)
        assertNull(m.status)
        assertNull(m.grade)
        assertEquals("COUNT", m.kind)
        val c = ask("Harbor Line Deli", "964 5th Ave, San Diego, CA 92101", 32.7154, -117.1605)!!
        assertEquals(InspectionStatus.CLOSED, c.status)
        assertEquals("2026-10-05", c.lastDate)
        assertEquals("Ordered closed", c.headline)
        assertEquals(InspectionStatus.PASS, c.history[1].status)
        val r = ask("Reopened Taco Shop", "940 5th Ave, San Diego, CA 92101", 32.7155, -117.1606)!!
        assertEquals("Approved to reopen", r.headline)
        assertNull(r.status)
    }

    @Test fun oneRequestPerPlaceWithTheFormBodyAndNoPhoneNumberAnywhere() {
        val r = ask("Cobalt Harbor Grill", "411 Broadway, San Diego, CA 92101")!!
        assertEquals(1, http.posts.size)
        assertTrue(http.gets.isEmpty())
        val (url, form, type) = http.posts[0]
        assertEquals("https://www.sdfoodinfo.org/restaurants/search.htm", url)
        assertEquals("lat=32.715400&lng=-117.160800&miles=0.1&page_count=40", form)
        assertTrue(type, type.startsWith("application/x-www-form-urlencoded"))
        assertEquals(1_500_000L, http.large[0])
        // no field of the model, and no value of the record, can hold a phone number
        for (c in listOf(SdFacility::class.java, SdInspection::class.java, SdViolation::class.java)) {
            assertFalse(c.simpleName, c.declaredFields.any { f -> listOf("phone", "owner", "contact", "mobile").any { it in f.name.lowercase() } })
        }
        assertFalse(r.toString().contains("555-01"))
    }

    @Test fun neverMatchesOnAnythingWeaker() {
        // the same street and block, another business
        assertNull(ask("Blue Anchor Pizzeria", "411 Broadway, San Diego, CA 92101"))
        // the name alone, 500 m from the listed position and at another address
        assertNull(ask("Cobalt Harbor Grill", "1200 Broadway, San Diego, CA 92101", 32.7200, -117.1608))
        // the right name at another house number of its street, away from the listed point
        assertNull(ask("Cobalt Harbor Grill", "800 Broadway, San Diego, CA 92101", 32.7189, -117.1608))
        // a facility with only a "No Access" visit has no row, and neither has one with no inspections
        assertNull(ask("No Visits Cafe", "920 4th Ave, San Diego, CA 92101", 32.7153, -117.1605))
        assertNull(ask("Bare Listing Bar", "930 4th Ave, San Diego, CA 92101", 32.7153, -117.1605))
        assertNotNull(ask("Cobalt Harbor Grill", "411 Broadway, San Diego, CA 92101"))
    }

    @Test fun aTransportWithoutPostOrAnEmptyAnswerIsAMissAndABadBodyIsAnError() {
        assertNull(runBlocking { SanDiegoSource(InspectionHttp { "x" }).lookup("Cobalt Harbor Grill", "411 Broadway, San Diego, CA 92101", 32.7154, -117.1608) })
        assertNull(runBlocking { SanDiegoSource(Fake(null)).lookup("Cobalt Harbor Grill", "411 Broadway, San Diego, CA 92101", 32.7154, -117.1608) })
        try { runBlocking { SanDiegoSource(Fake("<html>maintenance</html>")).lookup("Cobalt Harbor Grill", "411 Broadway, San Diego, CA 92101", 32.7154, -117.1608) }; throw AssertionError("expected a failure") } catch (e: InspectionFetchException) { /* not cached */ }
        assertTrue(SanDiegoSource(Fake("""{"result":[]}""")).parse("""{"result":[]}""").isEmpty())
    }

    @Test fun coverage() {
        val inside = mapOf("San Diego" to (32.7157 to -117.1611), "Escondido" to (33.1192 to -117.0864), "Oceanside" to (33.1959 to -117.3795), "El Cajon" to (32.7948 to -116.9625))
        for ((n, p) in inside) assertTrue(n, sd.covers(p.first, p.second, null))
        val outside = mapOf(
            "Tijuana" to (32.5149 to -117.0382), "Los Angeles" to (34.0522 to -118.2437), "Anaheim" to (33.8366 to -117.9143),
            "Palm Springs" to (33.8303 to -116.5453), "Yuma" to (32.6927 to -114.6277), "Sacramento" to (38.5816 to -121.4944),
        )
        for ((n, p) in outside) assertFalse(n, sd.covers(p.first, p.second, null))
    }

    @Test fun theCatalogHoldsItAfterTheEstonianList() {
        val ids = FoodInspections.all(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.SafetyHttp { _, _, _ -> null }), http).map { it.id }
        assertTrue(ids.indexOf("us-ca-sandiego") > ids.indexOf("bm-scores"))
        assertTrue("us-sc-foodgrades" in ids && "us-la-ebr" in ids)
    }
}
