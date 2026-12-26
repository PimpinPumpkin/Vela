package app.vela.core.indoor

import java.io.ByteArrayInputStream
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Overpass answers a query that ran out of memory or time with HTTP 200 and a `remark`. The fetcher must treat
 * that as a failed mirror (try the next, cache nothing) instead of "no venue here", and the query must ask for
 * enough memory that a big station complex does not hit the limit in the first place.
 */
class IndoorReplyCheckTest {
    private val oom = """{"version":0.6,"generator":"x","osm3s":{},"elements":[],"remark":"runtime error: Query ran out of memory in \"query\" at line 1. It would need at least 32 MB of RAM to continue."}"""
    private val timedOut = """{"version":0.6,"elements":[],"remark":"runtime error: Query timed out in \"recurse\" at line 9 after 26 seconds."}"""
    private val emptyOk = """{"version":0.6,"generator":"x","osm3s":{},"elements":[]}"""

    private fun fixtureText(): String =
        javaClass.classLoader!!.getResourceAsStream("indoor/venue_davis.json")!!.use { String(it.readBytes(), Charsets.UTF_8) }

    @Test fun runtimeErrorRemarksAreFailuresAndOtherRepliesAreNot() {
        assertTrue(IndoorReplyCheck.isFailure("runtime error: Query ran out of memory in \"query\" at line 1."))
        assertTrue(IndoorReplyCheck.isFailure("runtime error: Query timed out in \"recurse\" at line 3 after 26 seconds."))
        assertTrue(IndoorReplyCheck.isFailure("Too many requests"))
        assertFalse(IndoorReplyCheck.isFailure(null))
        assertFalse(IndoorReplyCheck.isFailure(""))
        assertFalse(IndoorReplyCheck.isFailure("Overpass is fine, nothing to say"))
    }

    @Test fun parseCheckedCarriesTheRemarkAndPlainParseStillWorks() {
        val p = IndoorParser.parseChecked(ByteArrayInputStream(oom.toByteArray()), 38.54, -121.74, "US")
        assertNull(p.venue)
        assertTrue(IndoorReplyCheck.isFailure(p.remark))
        val good = IndoorParser.parseChecked(ByteArrayInputStream(fixtureText().toByteArray()), 38.5444384, -121.7402785, "US")
        assertNotNull(good.venue)
        assertNull(good.remark)
        assertEquals("w900001", IndoorParser.parse(ByteArrayInputStream(fixtureText().toByteArray()), 38.5444384, -121.7402785, "US")!!.id)
    }

    private fun respond(req: Request, code: Int, body: String): Response =
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("fake")
            .body(body.toResponseBody("application/json".toMediaType())).build()

    private fun fetcher(vararg replies: Pair<Int, String>, seen: MutableList<String>): OkHttpIndoorFetcher {
        val eps = replies.indices.map { "https://mirror$it.example/api/interpreter" }
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            seen.add(req.url.host)
            val i = eps.indexOfFirst { it.contains(req.url.host) }
            respond(req, replies[i].first, replies[i].second)
        }).build()
        return OkHttpIndoorFetcher(client, endpoints = { eps })
    }

    @Test fun aMirrorThatRanOutOfMemoryHandsOverToTheNextOne() {
        val seen = ArrayList<String>()
        val out = fetcher(200 to oom, 200 to fixtureText(), seen = seen).fetch(38.5444384, -121.7402785, "US")
        assertEquals(listOf("mirror0.example", "mirror1.example"), seen)
        assertTrue(out is IndoorFetch.Done)
        assertEquals("w900001", (out as IndoorFetch.Done).venue!!.id)
    }

    @Test fun everyMirrorFailingIsAFailureNeverANoVenueAnswer() {
        val seen = ArrayList<String>()
        val out = fetcher(200 to oom, 200 to timedOut, seen = seen).fetch(38.5444384, -121.7402785, "US")
        assertEquals(2, seen.size)
        assertTrue("got $out", out is IndoorFetch.Failed)
    }

    @Test fun aCleanEmptyReplyIsStillNoVenue() {
        val seen = ArrayList<String>()
        val out = fetcher(200 to emptyOk, 200 to fixtureText(), seen = seen).fetch(38.5444384, -121.7402785, "US")
        assertEquals(1, seen.size) // the first mirror's clean answer stands
        assertTrue(out is IndoorFetch.Done)
        assertNull((out as IndoorFetch.Done).venue)
    }

    @Test fun theQueryAsksForRoomToHoldABigStationComplex() {
        val q = IndoorOverpass.query(38.5444384, -121.7402785)
        assertTrue(q.contains("[maxsize:100000000]"))
        assertFalse(q.contains("maxsize:30000000"))
    }
}
