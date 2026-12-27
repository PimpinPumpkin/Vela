package app.vela.core.airport

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Airports whose feed wants a value from their own page. Every page, script, value and reply here is made up. */
class AirportPageValueTest {
    private val before = AirportKeys.read
    private val made = "0123456789abcdef0123456789abcdef"
    private val remote = "fedcba9876543210fedcba9876543210"
    private var now = 1_000_000_000L

    init { AirportKeys.read = { emptyMap() } }

    @After fun reset() { AirportKeys.read = before }

    private class Call(val url: String, val headers: Map<String, String>)

    private class Fake(var answer: (String, Map<String, String>) -> AirportHttpReply?) : AirportHttp {
        val calls = ArrayList<Call>()
        override suspend fun get(url: String): AirportHttpReply? = get(url, emptyMap())
        override suspend fun get(url: String, headers: Map<String, String>): AirportHttpReply? {
            calls += Call(url, headers)
            return answer(url, headers)
        }
    }

    private fun ok(body: String) = AirportHttpReply(200, body)

    private val pitPage = """<script>${'$'}.ajax({url:"https://x",headers:{"Ocp-Apim-Subscription-Key":"$made"}})</script>"""
    private val pitFeed = """[{"queueName":"Standard","status":"Open","waitTime":7,"canDisplayData":true}]"""

    private fun adapters(pages: Fake, feeds: Fake): Map<String, AirportAdapter> {
        val map = LinkedHashMap<String, AirportAdapter>()
        val fetcher = AirportFetcher(feeds, { now }, timeoutMs = 500)
        val reader = PageReader(pages, timeoutMs = 500)
        registerKeyedAirports(map, fetcher, { now }, reader)
        registerJsonAirports(map, fetcher, { now }, reader)
        return map
    }

    @Test fun `the page is read once and its value goes to that airport's feed only`() = runBlocking {
        val pages = Fake { _, _ -> ok(pitPage) }
        val feeds = Fake { _, _ -> ok(pitFeed) }
        val pit = adapters(pages, feeds).getValue("PIT")
        assertTrue(pit.needsPage("PIT"))
        assertEquals(7, pit.fetch("PIT")!!.worstSecurityMinutes)
        assertFalse(pit.needsPage("PIT"))
        pit.fetch("PIT")
        assertEquals(listOf(PAGE_SOURCES.getValue("PIT").page), pages.calls.map { it.url })
        assertTrue(pages.calls.all { it.headers.isEmpty() })
        assertEquals(2, feeds.calls.size)
        assertTrue(feeds.calls.all { it.headers["Ocp-Apim-Subscription-Key"] == made && "acaa" in it.url })
    }

    @Test fun `a refused value is read once more and then the airport rests an hour`() = runBlocking {
        val pages = Fake { _, _ -> ok(pitPage) }
        val feeds = Fake { _, _ -> AirportHttpReply(401, null) }
        val pit = adapters(pages, feeds).getValue("PIT")
        assertNull(pit.fetch("PIT"))
        assertEquals(2, pages.calls.size)
        assertEquals(2, feeds.calls.size)
        now += PageValueAdapter.REST_MS - 1
        assertNull(pit.fetch("PIT"))
        assertEquals(2, pages.calls.size)
        assertEquals(2, feeds.calls.size)
        now += 2
        feeds.answer = { _, _ -> ok(pitFeed) }
        assertNotNull(pit.fetch("PIT"))
    }

    @Test fun `a 403 once reads the page again and shows the wait`() = runBlocking {
        var served = made
        val pages = Fake { _, _ -> ok(pitPage.replace(made, served)) }
        val feeds = Fake { _, h ->
            if (h["Ocp-Apim-Subscription-Key"] == served) ok(pitFeed) else AirportHttpReply(403, null)
        }
        val pit = adapters(pages, feeds).getValue("PIT")
        assertNotNull(pit.fetch("PIT"))
        served = remote
        assertNotNull(pit.fetch("PIT"))
        assertEquals(2, pages.calls.size)
    }

    @Test fun `a page that refuses or has no value rests the airport and the feed is never asked`() = runBlocking {
        for (reply in listOf(AirportHttpReply(403, null), ok("<title>Just a moment</title>"))) {
            val pages = Fake { _, _ -> reply }
            val feeds = Fake { _, _ -> ok(pitFeed) }
            val pit = adapters(pages, feeds).getValue("PIT")
            assertNull(pit.fetch("PIT"))
            assertNull(pit.fetch("PIT"))
            assertEquals(1, pages.calls.size)
            assertTrue(feeds.calls.isEmpty())
        }
    }

    @Test fun `a failed connection does not rest the airport`() = runBlocking {
        var up = false
        val pages = Fake { _, _ -> if (up) ok(pitPage) else null }
        val pit = adapters(pages, Fake { _, _ -> ok(pitFeed) }).getValue("PIT")
        assertNull(pit.fetch("PIT"))
        up = true
        assertNotNull(pit.fetch("PIT"))
    }

    @Test fun `a value in the remote settings is used without reading the page`() = runBlocking {
        AirportKeys.read = { mapOf("PIT" to remote) }
        val pages = Fake { _, _ -> ok(pitPage) }
        val feeds = Fake { _, _ -> ok(pitFeed) }
        val pit = adapters(pages, feeds).getValue("PIT")
        assertFalse(pit.needsPage("PIT"))
        assertNotNull(pit.fetch("PIT"))
        assertTrue(pages.calls.isEmpty())
        assertEquals(remote, feeds.calls.single().headers["Ocp-Apim-Subscription-Key"])
    }

    @Test fun `the named script is opened first then the other numbered ones from the last`() {
        val html = """<script src="/_next/static/chunks/11-a1.js"></script>
            <script src="https://other.example/_next/static/chunks/2114-b2.js"></script>
            <script src="/_next/static/chunks/2114-c3.js"></script>
            <link href="/_next/static/chunks/22-d4.js" rel="preload">
            <script src="/_next/static/chunks/framework-e5.js"></script>"""
        assertEquals(
            listOf("2114-c3.js", "22-d4.js", "11-a1.js"),
            PageReader.scriptUrls(html, PAGE_SOURCES.getValue("IAH")).map { it.substringAfterLast('/') },
        )
    }

    @Test fun `a value in a script is found there`() = runBlocking {
        val pages = Fake { url, _ ->
            when {
                url.endsWith(".js") && "2114" in url -> ok("""h={"Api-Key":"".concat(c||"$made"),"Api-Version":"1"}""")
                url.endsWith(".js") -> ok("nothing here")
                else -> ok("""<script src="/_next/static/chunks/9-a.js"></script><script src="/_next/static/chunks/2114-b.js"></script>""")
            }
        }
        val read = PageReader(pages, timeoutMs = 500).read(PAGE_SOURCES.getValue("HOU"))
        assertEquals(made, read.value)
        assertEquals(2, pages.calls.size)
        assertTrue(pages.calls.all { it.url.startsWith("https://www.fly2houston.com/") })
    }

    @Test fun `each airport's pattern finds a value written the way its page writes it`() {
        val written = mapOf(
            "DFW" to """static{this.API_KEY="$made"}""",
            "CLT" to """headers:{"Api-Version":t.VERSION,"Api-Key":"$made"}""",
            "MCO" to """headers:{"Api-Key":"".concat("$made")||0,"Api-Version":"140"}""",
            "IAH" to """headers:u||{"Api-Key":"".concat(c||"$made"),"Api-Version":"".concat(s||"100")}""",
            "HOU" to """headers:u||{"Api-Key":"".concat(c||"$made")}""",
            "CVG" to """headers:{"Api-Key":r||"".concat("$made"),"Api-Version":"100"}""",
            "DEN" to """const FLYFRU_TOKEN = '$made';""",
            "PIT" to pitPage,
            "MIA" to """new h({"x-apikey":"$made"})""",
            "LAS" to """<iframe src="https://embed.zensors.live/LAS/t0000/waitTimeExplorer?token=$made&amp;x=1">""",
            "CHS" to """<iframe src="https://embed.zensors.live/CHS/t0000/waitTimeExplorer?token=$made">""",
        )
        assertEquals(PAGE_SOURCES.keys, written.keys)
        for ((iata, text) in written) {
            assertEquals(iata, made, PAGE_SOURCES.getValue(iata).value.find(text)?.groupValues?.get(1))
        }
    }

    @Test fun `without a remote value every one of the eleven is supported and needs its page`() {
        val repository = AirportWaitRepository()
        for (iata in PAGE_SOURCES.keys) {
            assertTrue(iata, repository.isSupported(iata))
            assertTrue(iata, repository.needsPage(iata))
        }
        for (iata in listOf("SFO", "LHR", "YVR")) assertFalse(iata, repository.needsPage(iata))
    }

    @Test fun `a 403 on a keyed request starts no host backoff and a 429 does`() = runBlocking {
        var status = 403
        val fetcher = AirportFetcher(Fake { _, _ -> AirportHttpReply(status, null) }, { now }, timeoutMs = 500)
        assertEquals(403, fetcher.reply("https://example.test/a", emptyMap())!!.status)
        assertFalse(fetcher.backingOff("https://example.test/a"))
        status = 429
        fetcher.reply("https://example.test/a", emptyMap())
        assertTrue(fetcher.backingOff("https://example.test/a"))
    }

    @Test fun `an open row not updated for six hours is left out and a closed one stays`() {
        val nowMs = 2_000_000_000_000L
        fun row(name: String, open: Boolean, ageHours: Int) =
            """{"name":"$name","isOpen":$open,"waitSeconds":120,"lastUpdatedTimestamp":${nowMs / 1000 - ageHours * 3600}}"""
        val body = """{"data":{"wait_times":[${row("A", true, 1)},${row("B", true, 7)},${row("C", false, 100)}]}}"""
        assertEquals(listOf("A", "C"), MobiParser.parse(body, nowMs).map { it.name })
    }

    @Test fun `zensors minutes are rounded to the nearest and never under one`() {
        assertEquals(listOf(1, 1, 1, 2, 7), listOf(0.0, 1.1, 1.49, 1.5, 7.2).map(::zensorsMinutes))
    }
}
