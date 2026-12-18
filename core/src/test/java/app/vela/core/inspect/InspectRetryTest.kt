package app.vela.core.inspect

import app.vela.core.safety.SafetyFetcher
import app.vela.core.safety.SafetyHttp
import app.vela.core.safety.SafetyReply
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * sp-foodworld2-1201: New York City's open-data host answered 503 and 10 to 35 second replies on 2026-12-01 (measured: 6 of 15 position queries
 * refused, the rest 7 to 35 s), so the city feed showed no row for a famous deli. A 502, 503 or 504 gets up to two more tries (700 ms, then 1.4 s) that never
 * counts toward the host backoff; any other failure is still one request and no row.
 */
class InspectRetryTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()

    private class Server(val statuses: List<Int>, val ok: (String) -> String) : SafetyHttp {
        val urls = ArrayList<String>()
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
            urls.add(url)
            val st = if (urls.size <= statuses.size) statuses[urls.size - 1] else 200
            return if (st == 200) SafetyReply(200, ok(url)) else SafetyReply(st, "{\"message\":\"Service unavailable\"}")
        }
    }

    @Test fun aBusyHostIsAskedOnceMoreAndTheRowStillAppears() = runBlocking {
        val server = Server(listOf(503)) { u -> if ("distinct%20camis" in u || "distinct" in u) text("nyc_premises.json") else text("nyc_history.json") }
        val r = NycSource(SafetyFetcher(server)).lookup("Times Square Cafe", "1535 Broadway, New York, NY", 40.75826, -73.98547)
        assertNotNull(r)
        assertEquals("Grade A", r!!.headline)
        assertEquals(3, server.urls.size)
        assertEquals(server.urls[0], server.urls[1])
    }

    @Test fun threeBusyAnswersEndTheLookupWithoutCachingAMiss() = runBlocking {
        val server = Server(listOf(503, 503, 503, 503)) { text("nyc_premises.json") }
        var failed = false
        try {
            NycSource(SafetyFetcher(server)).lookup("Times Square Cafe", "1535 Broadway, New York, NY", 40.75826, -73.98547)
        } catch (e: InspectionFetchException) {
            failed = true
        }
        assertTrue(failed)
        assertEquals(3, server.urls.size)
    }

    @Test fun anotherFailureIsNotRetried() = runBlocking {
        val server = Server(listOf(500)) { text("nyc_premises.json") }
        var failed = false
        try {
            NycSource(SafetyFetcher(server)).lookup("Times Square Cafe", "1535 Broadway, New York, NY", 40.75826, -73.98547)
        } catch (e: InspectionFetchException) {
            failed = true
        }
        assertTrue(failed)
        assertEquals(1, server.urls.size)
    }
}
