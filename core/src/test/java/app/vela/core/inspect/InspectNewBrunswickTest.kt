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
 * sp-cafood-1203 part A: the New Brunswick food premises portal (a Hedgerow product, read one place at a time). The fixture is the portal's own
 * facility reply (fetched live 2026-12-03), cut to eight rows with invented business names; three of the five rating words are set by hand because
 * the sampled rows carried only Green and Dark Yellow.
 */
class InspectNewBrunswickTest {
    private val body = javaClass.getResource("/inspect/nb_gnb_facilities.json")!!.readText()
    private val def = HedgerowSites.all.first { it.id == "ca-nb-gnb" }

    private class Server(val reply: String?) : InspectionHttp, InspectionForm {
        val posts = ArrayList<String>()
        override suspend fun get(url: String): String? = null
        override suspend fun post(url: String, body: String, contentType: String): String? { posts.add("$url $body"); return reply }
    }

    private fun source(server: Server = Server(body)) = HedgerowSource(def, server)

    @Test fun aFrederictonCafeShowsItsGreenRating() = runBlocking {
        val server = Server(body)
        val r = source(server).lookup("Marlowe Hollow Cafe", "290 Main Street, Fredericton, NB E3A 1C9", 45.9753, -66.6470)
        assertNotNull(r)
        r!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Green rating", r.headline)
        assertEquals("2026-05-22", r.lastDate)
        assertEquals("RESULT", r.kind)
        assertEquals(1, server.posts.size)
        assertTrue(server.posts[0], server.posts[0].startsWith("https://hps-spsinspections.gnb.ca/api/v0/portal/disclosure/program/facilities {"))
        assertTrue(server.posts[0], "\"criteria\":\"marlowe\"" in server.posts[0] && "\"pageSize\":200" in server.posts[0])
        assertTrue(server.posts[0], "\"disclosureProgramId\":\"550facea-9ddd-4b93-804a-09c6eaaad4cb\"" in server.posts[0])
    }

    @Test fun theSameNameOnAnotherStreetIsTheOtherBranch() = runBlocking {
        val r = source().lookup("Marlowe Hollow Cafe", "2 Hub Lane, Moncton, NB E1C 9T5", 46.0970, -64.8147)
        assertNotNull(r)
        assertEquals("2026-09-16", r!!.lastDate)
    }

    @Test fun eachOfTheFiveColorsGetsTheLevelItsLegendGives() = runBlocking {
        val cases = listOf(
            Triple("Marlowe Hollow Cafe", "290 Main Street, Fredericton, NB" to (45.9753 to -66.6470), InspectionStatus.PASS to "Green rating"),
            Triple("Oakvane Noodle House", "1160 Hanwell Road, Fredericton, NB" to (45.9468 to -66.6929), InspectionStatus.CONDITIONAL to "Light yellow rating"),
            Triple("Brindle Fern Bakery", "376 Smythe St, Fredericton, NB" to (45.9599 to -66.6552), InspectionStatus.CONDITIONAL to "Dark yellow rating"),
            Triple("Tallow Ridge Grill", "612 King Street, Fredericton, NB" to (45.9599 to -66.6393), InspectionStatus.FAIL to "Striped red rating"),
            Triple("Quillon Pier Diner", "721 Main Street, Moncton, NB" to (46.0888 to -64.7768), InspectionStatus.CLOSED to "Red rating, license revoked"),
        )
        for ((name, where, want) in cases) {
            val r = source().lookup(name, where.first, where.second.first, where.second.second)
            assertNotNull(name, r)
            assertEquals(name, want.first, r!!.status)
            assertEquals(name, want.second, r.headline)
        }
    }

    @Test fun aColorWithNoLegendMeaningIsNeutralNotGuessed() {
        // the legend names five colors; any other word is not a rating at all, so no level can be drawn
        val s = source()
        assertNull(s.record(HedgerowSource.Facility("A Cafe", "1 Main St", "Purple", "2026-01-01", Double.NaN, Double.NaN)))
    }

    @Test fun aFacilityWithoutARatingIsNoResult() = runBlocking {
        assertNull(source().lookup("Pelham Quay Kitchen", "150 Canada Street, Moncton, NB", 46.0857, -64.7845))
    }

    @Test fun nameOnlyOrStreetOnlyIsNotAMatch() = runBlocking {
        // right street and house number, different business
        assertNull(source().lookup("Zephyr Dumpling Bar", "290 Main Street, Fredericton, NB E3A 1C9", 45.9753, -66.6470))
        // right name word, a street in the other city and no position near
        assertNull(source().lookup("Tallow Ridge Grill", "88 Mountain Road, Moncton, NB", 46.12, -64.85))
    }

    @Test fun aNameWithNoSearchableWordAsksNothing() = runBlocking {
        val server = Server(body)
        assertNull(source(server).lookup("A B", "1 Main St, Fredericton, NB", 45.96, -66.64))
        assertTrue(server.posts.isEmpty())
    }

    @Test fun anUnansweredSearchIsNoResultAndAnEmptyOneIsACleanMiss() = runBlocking {
        assertNull(source(Server(null)).lookup("Marlowe Hollow Cafe", "290 Main Street, Fredericton, NB", 45.9753, -66.6470))
        assertNull(source(Server("{\"result\":[]}")).lookup("Marlowe Hollow Cafe", "290 Main Street, Fredericton, NB", 45.9753, -66.6470))
    }

    @Test fun theSearchIsKeptSixHoursPerWord() = runBlocking {
        val server = Server(body)
        var now = 1_000L
        val s = HedgerowSource(def, server) { now }
        assertNotNull(s.lookup("Marlowe Hollow Cafe", "290 Main Street, Fredericton, NB", 45.9753, -66.6470))
        assertNotNull(s.lookup("Marlowe Hollow Cafe", "2 Hub Lane, Moncton, NB", 46.0970, -64.8147))
        assertEquals(1, server.posts.size)
        now += HedgerowSource.TTL_MS + 1
        assertNotNull(s.lookup("Marlowe Hollow Cafe", "290 Main Street, Fredericton, NB", 45.9753, -66.6470))
        assertEquals(2, server.posts.size)
    }

    @Test fun coverageIsNewBrunswickInsideCanadaOnly() {
        val s = source()
        assertTrue(s.covers(45.96, -66.64, null)) // Fredericton
        assertTrue(s.covers(46.09, -64.78, null)) // Moncton
        assertFalse(s.covers(46.12, -67.84, null)) // inside the box, in Maine
        assertFalse(s.covers(53.55, -113.49, null))
        assertFalse(s.covers(44.65, -63.58, null)) // Nova Scotia
    }

    @Test fun theDirectPortalIsAskedBeforeTheCityAggregator() {
        val ids = FoodInspections.all(SafetyFetcher(SafetyHttp { _, _, _ -> null }), OkInspectionHttp()).map { it.id }
        assertTrue(ids.indexOf("ca-nb-gnb") in 0 until ids.indexOf("passorfail"))
    }
}
