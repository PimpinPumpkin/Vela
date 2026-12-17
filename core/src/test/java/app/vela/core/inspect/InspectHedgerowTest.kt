package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * sp-foodworld3-1201: the Ontario Hedgerow disclosure portals (Ottawa, Haliburton Kawartha Pine Ridge, Middlesex-London). The fixtures are the
 * portal's own anonymous facility-list reply, trimmed to eight facilities per unit (fetched live 2026-12-01; the Ottawa list is 5,846 facilities).
 */
class InspectHedgerowTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private val cases = (Json.parseToJsonElement(text("hg_cases.json")) as JsonArray).map { it as JsonObject }
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    private fun site(id: String) = HedgerowSites.all.first { it.id == id }

    private class Server(val body: String) : InspectionHttp, InspectionForm {
        val posts = ArrayList<String>()
        override suspend fun get(url: String): String? = null
        override suspend fun post(url: String, body: String, contentType: String): String? = null
        override suspend fun postLarge(url: String, body: String, contentType: String, maxBytes: Long): String? { posts.add("$url $body"); return this.body }
    }

    private fun centre(id: String) = site(id).box.let { (it[0] + it[2]) / 2 to (it[1] + it[3]) / 2 }

    @Test fun nineRestaurantsInThreeUnitsShowTheirOwnRating() = runBlocking {
        assertEquals(9, cases.size)
        for (c in cases) {
            val id = c.s("id")!!
            val server = Server(text(c.s("fixture")!!))
            val s = HedgerowSource(site(id), server)
            val (lat, lng) = c.s("lat")?.toDoubleOrNull()?.takeIf { it != 0.0 }?.let { it to c.s("lng")!!.toDouble() } ?: centre(id)
            assertTrue("$id covers", s.covers(lat, lng, null))
            val r = s.lookup(c.s("name")!!, c.s("address"), lat, lng)
            assertNotNull("$id ${c.s("name")}", r)
            r!!
            val (st, title) = when (c.s("rating")!!.lowercase()) {
                "green" -> InspectionStatus.PASS to "Green rating"
                "yellow" -> InspectionStatus.CONDITIONAL to "Yellow rating"
                "low" -> InspectionStatus.PASS to "Low hazard rating"
                "moderate" -> InspectionStatus.CONDITIONAL to "Moderate hazard rating"
                "high" -> InspectionStatus.FAIL to "High hazard rating"
                "pass" -> InspectionStatus.PASS to "Pass"
                else -> InspectionStatus.CLOSED to "Closed"
            }
            assertEquals(st, r.status)
            assertEquals(title, r.headline)
            assertEquals(c.s("date"), r.lastDate)
            assertEquals(1, server.posts.size)
        }
    }

    @Test fun theListIsAskedOncePerSessionAndKeptSixHours() = runBlocking {
        val c = cases.first { it.s("id") == "ca-on-ottawa" }
        val server = Server(text(c.s("fixture")!!))
        var now = 1_000_000L
        val s = HedgerowSource(site("ca-on-ottawa"), server) { now }
        val (lat, lng) = centre("ca-on-ottawa")
        assertNotNull(s.lookup(c.s("name")!!, c.s("address"), lat, lng))
        assertNotNull(s.lookup(c.s("name")!!, c.s("address"), lat, lng))
        assertEquals(1, server.posts.size)
        now += HedgerowSource.TTL_MS + 1
        assertNotNull(s.lookup(c.s("name")!!, c.s("address"), lat, lng))
        assertEquals(2, server.posts.size)
        assertTrue(server.posts[0], server.posts[0].startsWith("https://inspections.ottawapublichealth.ca/api/v0/portal/disclosure/program/facilities {"))
        assertTrue(server.posts[0], "\"disclosureProgramId\":\"9b912a04-02a9-4059-8c5b-e1bc37410989\"" in server.posts[0])
    }

    @Test fun aDifferentBusinessIsNotMatched() = runBlocking {
        for (id in cases.map { it.s("id")!! }.distinct()) {
            val c = cases.first { it.s("id") == id }
            val (lat, lng) = centre(id)
            assertNull(HedgerowSource(site(id), Server(text(c.s("fixture")!!))).lookup("Zzyzx Qwerty Lounge", c.s("address"), lat, lng))
        }
    }

    @Test fun aFacilityWithoutARatingIsNoResult() {
        val s = HedgerowSource(site("ca-on-ottawa"), InspectionHttp { null })
        assertNull(s.record(HedgerowSource.Facility("A Cafe", "1 Main St", "", "2026-01-01", Double.NaN, Double.NaN)))
        assertNull(s.record(HedgerowSource.Facility("A Cafe", "1 Main St", "INFO_REDACTED", "2026-01-01", Double.NaN, Double.NaN)))
    }

    @Test fun anEmptyReplyIsAFailureNotACachedMiss() = runBlocking {
        val s = HedgerowSource(site("ca-on-ottawa"), Server("{\"result\":[]}"))
        var failed = false
        try { s.lookup("Anything Cafe", "1 Main St, Ottawa, ON", 45.4, -75.7) } catch (e: InspectionFetchException) { failed = true }
        assertTrue(failed)
    }

    @Test fun eachUnitIsAskedOnlyInsideItsOwnArea() {
        for (d in HedgerowSites.all) {
            val s = HedgerowSource(d, InspectionHttp { null })
            assertFalse(d.id, s.covers(51.5, -0.12, null))
            assertFalse(d.id, s.covers(49.28, -123.12, null))
        }
        assertTrue(HedgerowSource(site("ca-on-ottawa"), InspectionHttp { null }).covers(45.42, -75.69, null))
        assertFalse(HedgerowSource(site("ca-on-ottawa"), InspectionHttp { null }).covers(43.65, -79.38, null))
    }

    @Test fun theUnitListsAreCappedAtThreeAndLeastRecentlyUsedGoesFirst() {
        val c = UnitListCache(3)
        val one = listOf(HedgerowSource.Facility("A", "1 St", "Green", "2026-01-01", Double.NaN, Double.NaN))
        for (u in listOf("a", "b", "c")) c.put(u, 0L, one)
        assertEquals(3, c.size())
        c.get("a", 1L, 1_000L)
        c.put("d", 2L, one)
        assertEquals(3, c.size())
        assertNull(c.get("b", 3L, 1_000L))
        assertNotNull(c.get("a", 3L, 1_000L))
        assertNull(c.get("a", 5_000L, 1_000L))
    }

    @Test fun onlyTheRatedRowsAreKeptAfterTheScan() = runBlocking {
        val c = cases.first { it.s("id") == "ca-on-ottawa" }
        val cache = UnitListCache(3)
        val s = HedgerowSource(site("ca-on-ottawa"), Server(text(c.s("fixture")!!)), cache)
        val (lat, lng) = centre("ca-on-ottawa")
        assertNotNull(s.lookup(c.s("name")!!, c.s("address"), lat, lng))
        val kept = cache.get("ca-on-ottawa", 0L, Long.MAX_VALUE)!!
        assertTrue(kept.size in 3..8)
        assertTrue(kept.all { it.rating.isNotEmpty() })
    }
}
