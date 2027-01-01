package app.vela.core.airport

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

internal fun airportFixture(name: String): String =
    checkNotNull(AirportWaitTest::class.java.getResource("/airport/$name")) { "missing fixture $name" }.readText()

class AirportWaitTest {
    private val keys = listOf("DFW", "CVG", "PIT", "MIA", "CLT", "MCO", "IAH", "HOU", "DEN", "LAS", "CHS").associateWith { "test-key-0123456789" }
    init { AirportKeys.read = { keys } }

    private val yvrNight = airportFixture("catsa_yvr_night.html")
    private val yvrDay = airportFixture("catsa_yvr_day_synthetic.html")
    private val yyzNight = airportFixture("catsa_yyz_night.html")

    private class Clock(var now: Long = 1_000_000L) : () -> Long {
        override fun invoke() = now
    }

    /** Scripted transport: answers by URL, records every request. */
    private class Fake(val answer: suspend (String) -> AirportHttpReply?) : AirportHttp {
        val urls = ArrayList<String>()
        override suspend fun get(url: String): AirportHttpReply? {
            urls += url
            return answer(url)
        }
    }

    private fun ok(body: String) = AirportHttpReply(200, body)

    private fun repo(http: AirportHttp, clock: Clock = Clock()): AirportWaitRepository {
        val fetcher = AirportFetcher(http, clock, timeoutMs = 500)
        return AirportWaitRepository(AirportAdapters.default(fetcher, clock), clock)
    }

    // ---- CATSA ----

    @Test fun `CATSA overnight page keeps the one figure and marks the rest unknown`() {
        val list = CatsaParser.parse(yvrNight)
        assertEquals(5, list.size)
        val intl = list.first { it.name == "D - International" }
        assertEquals("International", intl.serves)
        assertEquals(0, intl.minMinutes)
        assertEquals(5, intl.maxMinutes)
        assertEquals(CheckpointStatus.OPEN, intl.status)
        assertEquals("0–5 min", intl.label)
        assertEquals(WaitSeverity.GREEN, intl.severity)
        val others = list.filter { it !== intl }
        assertTrue(others.all { it.status == CheckpointStatus.UNKNOWN && !it.hasMinutes && it.label == null })
        assertEquals("Canada", list.first { it.name.startsWith("ABC") }.serves)
        assertEquals("Canada", list.first { it.name.startsWith("Security Point 3") }.serves)
        assertNull(list.first { it.name == "ITCPF" }.serves)
    }

    @Test fun `CATSA page with nothing available is the normal overnight state`() {
        val list = CatsaParser.parse(yyzNight)
        assertEquals(7, list.size)
        assertTrue(list.all { it.status == CheckpointStatus.UNKNOWN && !it.hasMinutes })
        assertEquals("Level 2 Domestic", list.first { it.name == "T1 - Level 2 Domestic" }.serves)
        val w = AirportWait("YYZ", list, "x", 0L)
        assertTrue(w.noData)
        assertEquals(WaitSeverity.UNKNOWN, w.severity)
        assertNull(w.worstSecurityMinutes)
    }

    @Test fun `CATSA synthetic daytime page reads ranges open ends and closed`() {
        val list = CatsaParser.parse(yvrDay)
        val byName = list.associateBy { it.name }
        assertEquals(10 to 20, byName.getValue("ABC - Canada").let { it.minMinutes to it.maxMinutes })
        assertEquals(WaitSeverity.AMBER, byName.getValue("ABC - Canada").severity)
        val plus = byName.getValue("E - United States")
        assertEquals(30, plus.minMinutes)
        assertNull(plus.maxMinutes)
        assertEquals("30+ min", plus.label)
        assertEquals(WaitSeverity.RED, plus.severity)
        val closed = byName.getValue("ITCPF")
        assertEquals(CheckpointStatus.CLOSED, closed.status)
        assertEquals(WaitSeverity.UNKNOWN, closed.severity)
        assertEquals(35 to 45, byName.getValue("Security Point 3 – Canada").let { it.minMinutes to it.maxMinutes })
        val w = AirportWait("YVR", list, "x", 0L)
        assertFalse(w.noData)
        assertEquals(45, w.worstSecurityMinutes)
        assertEquals(WaitSeverity.RED, w.severity)
    }

    @Test fun `CATSA cells survive entities hyphens and a replacement character`() {
        val html = """
            <table><tbody>
            <tr><th>Checkpoint name</th><th>Wait time</th></tr>
            <tr><td>T1 &amp; T2 &#8211; Domestic </td><td>5&ndash;10&nbsp;min</td></tr>
            <tr><td>Gate <b>B</b></td><td>0-5 min</td></tr>
            <tr><td>Gate C</td><td>0�5&nbsp;min</td></tr>
            <tr><td>only one cell</td></tr>
            </tbody></table>""".trimIndent().replace("\\uFFFD", "�")
        val list = CatsaParser.parse(html)
        assertEquals(3, list.size)
        assertEquals("T1 & T2 – Domestic", list[0].name)
        assertEquals("Domestic", list[0].serves)
        assertEquals(5 to 10, list[0].minMinutes to list[0].maxMinutes)
        assertEquals("Gate B", list[1].name)
        assertEquals(0 to 5, list[1].minMinutes to list[1].maxMinutes)
        assertEquals(0 to 5, list[2].minMinutes to list[2].maxMinutes)
        assertTrue(CatsaParser.parse("<html>maintenance</html>").isEmpty())
    }

    @Test fun `wait phrases`() {
        fun p(s: String) = WaitText.parse(s)?.let { Triple(it.min, it.max, it.closed) }
        assertEquals(Triple(0, 5, false), p("0-5 min"))
        assertEquals(Triple(10, 20, false), p("10-20 minutes"))
        assertEquals(Triple(0, 5, false), p("max. 5 minutes"))
        assertEquals(Triple(0, 10, false), p("max. of 10 minutes"))
        assertEquals(Triple(30, null, false), p("min. of 30 minutes"))
        assertEquals(Triple(30, null, false), p("30+ min"))
        assertEquals(Triple(19, 19, false), p("19 min"))
        assertEquals(Triple(null, null, true), p("closed"))
        assertNull(p("Not available"))
        assertNull(p(""))
    }

    // ---- JSON adapters ----

    @Test fun `Dublin gives one figure per terminal`() {
        val list = DublinParser.parse(airportFixture("dub.json"))
        assertEquals(listOf("Terminal 1", "Terminal 2"), list.map { it.name })
        assertEquals(19, list[0].minMinutes)
        assertEquals(19, list[0].maxMinutes)
        assertEquals(WaitSeverity.AMBER, list[0].severity)
        assertEquals(WaitSeverity.GREEN, list[1].severity)
        val odd = DublinParser.parse("""{"T1":"","T2":"closed","note":"x"}""")
        assertEquals(2, odd.size)
        assertTrue(odd.all { it.status == CheckpointStatus.UNKNOWN && !it.hasMinutes })
    }

    @Test fun `Frankfurt keeps security and passport and drops the other categories`() {
        val list = FrankfurtParser.parse(airportFixture("fra.json"))
        assertEquals(19, list.size)
        assertEquals(8, list.count { it.kind == CheckpointKind.SECURITY })
        assertEquals(11, list.count { it.kind == CheckpointKind.PASSPORT })
        val z = list.first { it.name == "Security checkpoint, Concourse Z" }
        assertEquals(10 to 20, z.minMinutes to z.maxMinutes)
        assertEquals("Concourse A", list.first { it.name == "Security checkpoint, Concourse A" }.serves)
        val over = list.first { it.name == "Passport control concourse A (1st floor)" }
        assertEquals(30, over.minMinutes)
        assertNull(over.maxMinutes)
        assertTrue(list.any { it.status == CheckpointStatus.CLOSED && it.kind == CheckpointKind.PASSPORT })
        val a = list.first { it.name == "Security checkpoint, Concourse A" }
        assertEquals(0 to 10, a.minMinutes to a.maxMinutes)
        assertEquals(WaitSeverity.GREEN, a.severity)
    }

    @Test fun `Salt Lake reads the live figure and the PreCheck status rows`() {
        val list = SaltLakeParser.parse(airportFixture("slc.json"))
        val main = list.first { it.kind == CheckpointKind.SECURITY }
        assertEquals(0, main.maxMinutes)
        assertEquals(CheckpointStatus.OPEN, main.status)
        val pre = list.filter { it.kind == CheckpointKind.SECURITY_PRECHECK }
        assertEquals(2, pre.size)
        assertTrue(pre.all { it.status == CheckpointStatus.CLOSED && it.serves == "Terminal 1" && !it.hasMinutes })
        assertEquals("Terminal 1 Checkpoint 1 PreCheck", pre[0].name)
        assertTrue(SaltLakeParser.parse("""{"rightnow":null}""").isEmpty())
    }

    @Test fun `Detroit reads minutes per checkpoint`() {
        val list = DetroitParser.parse(airportFixture("dtw.json"))
        assertEquals(listOf("Evans", "McNamara"), list.map { it.name })
        assertTrue(list.all { it.minMinutes == 0 && it.maxMinutes == 0 && it.status == CheckpointStatus.OPEN })
    }

    @Test fun `Cleveland gives a word and no minutes`() {
        val list = ClevelandParser.parse(airportFixture("cle.json"))
        assertEquals(listOf("Checkpoint A", "Checkpoint B", "Checkpoint C"), list.map { it.name })
        assertTrue(list.all { it.note == "low" && !it.hasMinutes && it.label == null })
        assertEquals(WaitSeverity.GREEN, list[0].severity)
        val busy = ClevelandParser.parse("""[{"field_json":{"a":"high"}}]""")
        assertEquals(WaitSeverity.RED, busy.single().severity)
        assertEquals(WaitSeverity.RED, AirportWait("CLE", busy, "x", 0L).severity)
    }

    @Test fun `Portland reads dwell minutes closed flags and opening hours`() {
        val list = PortlandParser.parse(airportFixture("pdx.json"))
        assertEquals(4, list.size)
        val north = list.first { it.name == "North General" }
        assertEquals(CheckpointStatus.OPEN, north.status)
        assertEquals(0, north.maxMinutes)
        assertEquals("03:15–21:30", north.hours)
        assertEquals(CheckpointKind.SECURITY, north.kind)
        val northPre = list.first { it.name == "North PreCheck" }
        assertEquals(CheckpointKind.SECURITY_PRECHECK, northPre.kind)
        val south = list.filter { it.serves == "South" }
        assertTrue(south.all { it.status == CheckpointStatus.CLOSED && !it.hasMinutes })
        assertEquals("03:15–20:45", south[0].hours)
    }

    @Test fun `a malformed reply is null never an exception`() {
        val r = repo(Fake { ok("<html>not json</html>") })
        for (code in listOf("DUB", "FRA", "SLC", "DTW", "PDX", "CLE", "YVR")) {
            assertNull(code, runBlocking { r.forAirport(code) })
        }
    }

    // ---- severity ----

    @Test fun `severity is green under 15 amber to 30 red over 30`() {
        assertEquals(WaitSeverity.GREEN, WaitSeverity.ofMinutes(0))
        assertEquals(WaitSeverity.GREEN, WaitSeverity.ofMinutes(14))
        assertEquals(WaitSeverity.AMBER, WaitSeverity.ofMinutes(15))
        assertEquals(WaitSeverity.AMBER, WaitSeverity.ofMinutes(30))
        assertEquals(WaitSeverity.RED, WaitSeverity.ofMinutes(31))
        assertEquals(WaitSeverity.UNKNOWN, WaitSeverity.ofMinutes(null))
        // based on the top of the range
        assertEquals(WaitSeverity.AMBER, Checkpoint("a", minMinutes = 10, maxMinutes = 20, status = CheckpointStatus.OPEN).severity)
        assertEquals(WaitSeverity.UNKNOWN, Checkpoint("a", minMinutes = 10, maxMinutes = 20, status = CheckpointStatus.CLOSED).severity)
    }

    @Test fun `airport severity ignores closed checkpoints and passport control`() {
        val w = AirportWait(
            "FRA",
            listOf(
                Checkpoint("p", kind = CheckpointKind.PASSPORT, minMinutes = 0, maxMinutes = 60, status = CheckpointStatus.OPEN),
                Checkpoint("c", minMinutes = 0, maxMinutes = 90, status = CheckpointStatus.CLOSED),
                Checkpoint("s", minMinutes = 5, maxMinutes = 12, status = CheckpointStatus.OPEN),
            ),
            "x", 0L,
        )
        assertEquals(12, w.worstSecurityMinutes)
        assertEquals(WaitSeverity.GREEN, w.severity)
    }

    // ---- registry and repository ----

    @Test fun `registry covers the 17 CATSA airports and the single-airport feeds and nothing else`() {
        val r = repo(Fake { null })
        assertEquals(17, CATSA_SLUGS.size)
        assertTrue(CATSA_SLUGS.keys.all { r.isSupported(it) })
        listOf("DUB", "FRA", "SLC", "DTW", "PDX", "CLE").forEach { assertTrue(it, r.isSupported(it)) }
        // 2026-11-29: 22 airports added; 2026-12-07: 36 direct feeds + 326 secondary live/estimate feeds across all 6 continents; registry is 407.
        listOf("DFW", "CVG", "PIT", "MIA", "LHR", "IST", "TPE", "JFK", "LGA", "EWR", "ICN", "GMP", "PUS", "CJU", "ATL", "LAS",
            "SFO", "NRT", "JAX", "OMA", "STL", "BLQ",
            "CLT", "MCO", "IAH", "HOU", "DCA", "IAD", "DEN", "PHL", "CHS", "GSP", "BNA", "BWI", "MSP", "MHT", "CMH",
            "BER", "DUS", "MUC", "CGN", "ARN", "GOT", "OSL", "BGO", "SVG", "CPH", "HEL", "BUD", "LUX", "FCO",
            "HYD", "BLR", "TAE", "CJJ", "HND", "SYD", "BOG",
            "AMS", "CDG", "MAD", "ZRH", "DOH", "BOS", "SEA", "SAN", "DXB", "JNB", "CAI", "SIN", "DEL", "GRU", "MEX", "MEL", "AKL")
            .forEach { assertTrue(it, r.isSupported(it)) }
        assertEquals(407, AirportAdapters.default().size)
        assertTrue(r.isSupported(" yvr "))
        assertFalse(r.isSupported("PHX")) // needs a published third-party key
        assertFalse(r.isSupported("XXX"))
        assertFalse(r.isSupported(""))
    }

    @Test fun `forAirport asks the national page for a Canadian code and attributes the source`() = runBlocking {
        val http = Fake { ok(yvrDay) }
        val clock = Clock(5_000L)
        val w = repo(http, clock).forAirport("yvr")
        assertNotNull(w)
        assertEquals(listOf("https://www.catsa-acsta.gc.ca/en/airport/vancouver-international-airport"), http.urls)
        assertEquals("YVR", w!!.airport)
        assertEquals("catsa-acsta.gc.ca", w.source)
        assertEquals(5_000L, w.fetchedAtMs)
        assertEquals(5, w.checkpoints.size)
    }

    @Test fun `an unsupported airport makes no request`() = runBlocking {
        val http = Fake { ok("{}") }
        assertNull(repo(http).forAirport("PHX"))
        assertTrue(http.urls.isEmpty())
    }

    @Test fun `three minute cache means one request per airport`() = runBlocking {
        val http = Fake { ok(airportFixture("dub.json")) }
        val clock = Clock()
        val r = repo(http, clock)
        val a = r.forAirport("DUB")
        clock.now += 2 * 60_000L + 59_000L
        val b = r.forAirport("DUB")
        assertEquals(1, http.urls.size)
        assertTrue(a === b)
        assertNotNull(r.cached("DUB"))
        clock.now += 2_000L // 3 min and 1 s since the fetch
        assertNull(r.cached("DUB"))
        r.forAirport("DUB")
        assertEquals(2, http.urls.size)
        r.forAirport("FRA") // another airport has its own entry
        assertEquals(3, http.urls.size)
    }

    @Test fun `a failed lookup is remembered for 30 seconds only`() = runBlocking {
        val http = Fake { null }
        val clock = Clock()
        val r = repo(http, clock)
        assertNull(r.forAirport("DUB"))
        assertNull(r.forAirport("DUB"))
        assertEquals(1, http.urls.size)
        clock.now += 31_000L
        assertNull(r.forAirport("DUB"))
        assertEquals(2, http.urls.size)
    }

    @Test fun `concurrent callers for one airport share one request`() = runBlocking {
        val http = Fake { delay(80); ok(airportFixture("dtw.json")) }
        val r = repo(http)
        val all = (1..4).map { async { r.forAirport("DTW") } }.awaitAll()
        assertEquals(1, http.urls.size)
        assertTrue(all.all { it != null && it.checkpoints.size == 2 })
    }

    // ---- transport behavior ----

    @Test fun `403 429 and 503 start a backoff per host that doubles and ends`() = runBlocking {
        val clock = Clock()
        for (status in listOf(403, 429, 503)) {
            val http = Fake { AirportHttpReply(status, null) }
            val f = AirportFetcher(http, clock, timeoutMs = 500, backoffBaseMs = 5 * 60_000L)
            val url = "https://example.test/a"
            assertNull(f.get(url))
            assertTrue(f.backingOff(url))
            assertNull(f.get(url))
            assertNull(f.get("https://example.test/b")) // same host
            assertEquals(1, http.urls.size)
            assertFalse(f.backingOff("https://other.test/a"))
            clock.now += 5 * 60_000L + 1
            assertFalse(f.backingOff(url))
            assertNull(f.get(url))
            assertEquals(2, http.urls.size)
            clock.now += 5 * 60_000L + 1 // the second failure doubled the wait to 10 minutes
            assertTrue(f.backingOff(url))
            clock.now += 5 * 60_000L
            assertFalse(f.backingOff(url))
        }
    }

    @Test fun `a 404 or a socket failure is not a backoff`() = runBlocking {
        val http = Fake { AirportHttpReply(404, null) }
        val f = AirportFetcher(http, Clock(), timeoutMs = 500)
        assertNull(f.get("https://example.test/a"))
        assertFalse(f.backingOff("https://example.test/a"))
        assertNull(AirportFetcher(Fake { null }, Clock()).get("https://example.test/a"))
    }

    @Test fun `a hung request times out to null`() = runBlocking {
        val f = AirportFetcher(Fake { delay(10_000); ok("{}") }, Clock(), timeoutMs = 50)
        assertNull(f.get("https://example.test/a"))
    }

    @Test fun `a transport exception is null but cancellation is rethrown`() = runBlocking {
        val f = AirportFetcher(Fake { throw IllegalStateException("boom") }, Clock())
        assertNull(f.get("https://example.test/a"))
        val c = AirportFetcher(Fake { throw CancellationException("stop") }, Clock())
        try {
            c.get("https://example.test/a")
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            // expected
        }
        val r = AirportWaitRepository(AirportAdapters.default(c), Clock())
        try {
            r.forAirport("DUB")
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            // expected
        }
    }
}
