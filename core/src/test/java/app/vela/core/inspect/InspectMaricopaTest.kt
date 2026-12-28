package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Maricopa County Environmental Services (us-az-maricopa). The fixtures are trimmed copies of the site's reply shapes (the search page with its anti-forgery
 * token, the JSON search, the permit pages) with invented business names and real street names of Phoenix and Mesa. No network: the transport is a fake that counts requests.
 */
class InspectMaricopaTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private val page = text("us2_mar_page.html")
    private val search = text("us2_mar_search.json")

    private class Fake(val page: String, val searches: (String) -> String, val permits: Map<String, String>) : InspectionHttp, InspectionForm {
        val gets = ArrayList<String>()
        val posts = ArrayList<String>()
        val headers = ArrayList<Map<String, String>>()
        override suspend fun get(url: String): String? {
            gets.add(url)
            return if (url == MaricopaSource.PAGE_URL) page else permits[url.substringAfterLast('/')]
        }
        override suspend fun post(url: String, body: String, contentType: String): String? = postWith(url, body, contentType, emptyMap(), 0)
        override suspend fun postWith(url: String, body: String, contentType: String, headers: Map<String, String>, maxBytes: Long): String? {
            posts.add(java.net.URLDecoder.decode(body, "UTF-8"))
            this.headers.add(headers)
            return searches(body)
        }
    }

    private val permits = mapOf("FD-90001" to text("us2_mar_permit_1.html"), "FD-90002" to text("us2_mar_permit_2.html"), "FD-90003" to text("us2_mar_permit_3.html"))
    private fun fake(s: (String) -> String = { search }) = Fake(page, s, permits)
    private fun ask(f: Fake, name: String, addr: String?) = runBlocking { MaricopaSource(f).lookup(name, addr, 33.48, -112.07) }

    @Test fun aGradedPlaceReadsItsLetterAndPriorityCountAndTakesThreeRequests() {
        val f = fake()
        val r = ask(f, "Saguaro Smoke BBQ", "3200 N Central Ave, Phoenix, AZ 85012")!!
        assertEquals("Grade A", r.headline)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("A", r.grade)
        assertEquals("2026-10-19", r.lastDate)
        assertEquals("RESULT", r.kind)
        assertEquals("Maricopa County Environmental Services Department", r.authority)
        assertEquals("https://envapp.maricopa.gov/Permit/PermitResults/FD-90001", r.sourceUrl)
        // the review visit has no grade and is left out
        assertEquals(listOf("2026-10-19", "2026-02-10"), r.history.map { it.date })
        assertEquals("Grade A: No priority violations", r.history[0].result)
        // the session page, one search (name word plus ZIP), the permit page
        assertEquals(listOf(MaricopaSource.PAGE_URL, "https://envapp.maricopa.gov/Permit/PermitResults/FD-90001"), f.gets)
        assertEquals(1, f.posts.size)
        assertTrue(f.posts[0], "licenseSearchParams[BusinessName]=saguaro" in f.posts[0] && "licenseSearchParams[Zip]=85012" in f.posts[0])
        assertTrue(f.posts[0], "__RequestVerificationToken=CfDJ8-INVENTED-TOKEN-123" in f.posts[0])
        assertEquals("CfDJ8-INVENTED-TOKEN-123", f.headers[0]["RequestVerificationToken"])
        assertEquals("XMLHttpRequest", f.headers[0]["X-Requested-With"])
    }

    /** The search page takes 4 to 10 s, a usual request ends after 6: it goes the way of the large replies, which may take 25. */
    @Test fun theSlowSearchPageIsGivenItsTime() {
        val inner = fake()
        val slow = object : InspectionHttp by inner, InspectionForm by inner, InspectionLargeGet {
            override suspend fun get(url: String): String? = if (url == MaricopaSource.PAGE_URL) throw InspectionFetchException("io") else inner.get(url)
            override suspend fun getLarge(url: String, maxBytes: Long): String? = inner.get(url)
        }
        assertEquals(1, runBlocking { MaricopaSource(slow).lookup("Saguaro Smoke BBQ", "3200 N Central Ave, Phoenix, AZ 85012", 33.48, -112.07) }?.history?.size?.coerceAtMost(1))
    }

    @Test fun theSessionIsKeptForTheNextPlace() {
        val f = fake()
        val s = MaricopaSource(f)
        runBlocking {
            s.lookup("Saguaro Smoke BBQ", "3200 N Central Ave, Phoenix, AZ 85012", 33.48, -112.07)
            s.lookup("Desert Bloom Cafe", "1920 S Country Club Dr, Mesa, AZ 85210", 33.40, -111.83)
        }
        assertEquals(1, f.gets.count { it == MaricopaSource.PAGE_URL })
        assertEquals(2, f.posts.size)
    }

    @Test fun levelsAndTheNeutralVisits() {
        val s = MaricopaSource(fake())
        val v = s.inspections(permits.getValue("FD-90002"))
        // R (re-inspection) has no grade and is left out; A+ is the Cutting Edge A
        assertEquals(listOf("NOT PARTICIPATING", "B", "C", "D", "A+"), v.map { it.grade })
        assertEquals(InspectionStatus.PASS, s.level("A+"))
        assertEquals(InspectionStatus.CONDITIONAL, s.level("B"))
        assertEquals(InspectionStatus.FAIL, s.level("C"))
        assertEquals(InspectionStatus.FAIL, s.level("D"))
        assertNull(s.level("NOT PARTICIPATING"))
        val r = s.record("FD-90002", v)!!
        // the newest visit is "Not Participating": the count only, no grade, no level
        assertNull(r.status)
        assertNull(r.grade)
        assertEquals("COUNT", r.kind)
        assertEquals("2 priority violations", r.headline)
        assertEquals(listOf("2 priority violations", "Grade B: 1 priority violation", "Grade C: 2 priority violations", "Grade D: 4 priority violations", "Grade A+: No priority violations"), r.history.map { it.result })
        assertEquals(listOf(null, InspectionStatus.CONDITIONAL, InspectionStatus.FAIL, InspectionStatus.FAIL, InspectionStatus.PASS), r.history.map { it.status })
        assertEquals("No priority violations", s.record("FD-90003", s.inspections(permits.getValue("FD-90003")))!!.headline)
    }

    @Test fun aSecondSearchByHouseNumberAndStreetWhenTheNameSearchFindsNothing() {
        val f = fake { body -> if ("[BusinessName]=&" in java.net.URLDecoder.decode(body, "UTF-8")) search else """{"data":[]}""" }
        val r = ask(f, "Desert Bloom Cafe", "1920 S Country Club Dr, Mesa, AZ 85210")
        assertNotNull(r)
        assertEquals(2, f.posts.size)
        assertTrue(f.posts[1], "licenseSearchParams[AddressNum]=1920" in f.posts[1] && "licenseSearchParams[StreetName]=" in f.posts[1])
        // three requests at most after the session page
        assertEquals(1 + 1, f.gets.size)
        assertEquals("No priority violations", r!!.headline)
    }

    @Test fun anotherBusinessOnTheSameStreetAndANameAloneAreNotMatched() {
        assertNull(ask(fake(), "Blue Mesa Noodles", "3200 N Central Ave, Phoenix, AZ 85012"))
        assertNull(ask(fake(), "Saguaro Smoke BBQ", "9999 N Central Ave, Phoenix, AZ 85012"))
        val f = fake()
        assertNull(ask(f, "Saguaro Smoke BBQ", null))
        assertEquals(1, f.posts.size) // by name alone
        // the mobile permit of the same name is not a premises
        assertEquals(3, MaricopaSource(fake()).permits(search).size)
        assertEquals(listOf("FD-90001", "FD-90002", "FD-90003"), MaricopaSource(fake()).permits(search).map { it.key })
    }

    @Test fun coverageIsTheCountyBox() {
        val s = MaricopaSource(fake())
        assertTrue(s.covers(33.4484, -112.0740, null)) // Phoenix
        assertTrue(s.covers(33.4152, -111.8315, null)) // Mesa
        assertFalse(s.covers(32.2226, -110.9747, null)) // Tucson
        assertFalse(s.covers(34.5400, -112.4685, null)) // Prescott
        assertFalse(s.covers(32.6927, -114.6277, null)) // Yuma
    }

    @Test fun ownerPhoneAndEmailInTheReplyAreNeverReadKeptOrShown() {
        for (c in listOf(Premises::class.java, MaricopaSource.Visit::class.java)) {
            assertFalse(c.simpleName, c.declaredFields.any { f -> listOf("owner", "phone", "email", "mail", "contact", "notes").any { it in f.name.lowercase() } })
        }
        val r = ask(fake(), "Saguaro Smoke BBQ", "3200 N Central Ave, Phoenix, AZ 85012")!!
        for (secret in listOf("602-555-0100", "example.invalid", "INVENTED OWNER")) assertFalse(secret, r.toString().contains(secret))
    }

    @Test fun failuresAreErrorsAndABadReplyIsNotAMatch() {
        try { ask(Fake("<html>no token</html>", { search }, permits), "Saguaro Smoke BBQ", "3200 N Central Ave, Phoenix, AZ 85012"); throw AssertionError("expected a failure") } catch (e: InspectionFetchException) { /* not cached */ }
        try { ask(fake { "<html>maintenance</html>" }, "Saguaro Smoke BBQ", "3200 N Central Ave, Phoenix, AZ 85012"); throw AssertionError("expected a failure") } catch (e: InspectionFetchException) { /* not cached */ }
    }
}
