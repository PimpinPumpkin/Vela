package app.vela.core.airport

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AirportAdaptersKeyedTest {
    private val keys = listOf("DFW", "CVG", "PIT", "MIA", "CLT", "MCO", "IAH", "HOU", "DEN", "LAS", "CHS").associateWith { "test-key-0123456789" }
    init { AirportKeys.read = { keys } }


    /** An old-style fake that only implements the original single method: it must keep working unchanged. */
    private class OldFake(val answer: suspend (String) -> AirportHttpReply?) : AirportHttp {
        val urls = ArrayList<String>()
        override suspend fun get(url: String): AirportHttpReply? {
            urls += url
            return answer(url)
        }
    }

    /** A fake that also captures headers and POST bodies. */
    private class KeyedFake(val answer: suspend (String) -> AirportHttpReply?) : AirportHttp {
        data class Call(val method: String, val url: String, val headers: Map<String, String>, val body: String?, val contentType: String?)

        val calls = ArrayList<Call>()
        override suspend fun get(url: String): AirportHttpReply? = get(url, emptyMap())
        override suspend fun get(url: String, headers: Map<String, String>): AirportHttpReply? {
            calls += Call("GET", url, headers, null, null)
            return answer(url)
        }

        override suspend fun post(url: String, body: String, contentType: String, headers: Map<String, String>): AirportHttpReply? {
            calls += Call("POST", url, headers, body, contentType)
            return answer(url)
        }
    }

    private fun ok(body: String) = AirportHttpReply(200, body)
    private fun fixture(name: String): String = airportFixture(name)

    // ---- transports ----

    @Test fun `an old fake still serves the original get and the fetcher backoff`() = runBlocking {
        val http = OldFake { AirportHttpReply(403, null) }
        val fetcher = AirportFetcher(http, { 1_000_000L }, timeoutMs = 500, backoffBaseMs = 300_000L)
        assertNull(fetcher.get("https://example.test/a"))
        assertTrue(fetcher.backingOff("https://example.test/a"))
        assertNull(fetcher.get("https://example.test/b"))
        assertEquals(1, http.urls.size)
        // An old fake cannot POST: the default answers null, never a crash.
        assertNull(fetcher.post("https://example.test/a", "{}", "application/json"))
    }

    @Test fun `airport http sam lambda fake compiles and serves`() = runBlocking {
        val http: AirportHttp = AirportHttp { url -> AirportHttpReply(200, """{"data":{"wait_times":[]}}""") }
        assertEquals(200, http.get("https://example.test/a")?.status)
        assertEquals(200, http.get("https://example.test/a", mapOf("X" to "Y"))?.status)
        assertNull(http.post("https://example.test/a", "{}", "text/plain", emptyMap()))
    }

    @Test fun `post goes through the same timeout and backoff`() = runBlocking {
        var now = 1_000_000L
        val http = KeyedFake { AirportHttpReply(503, null) }
        val fetcher = AirportFetcher(http, { now }, timeoutMs = 500, backoffBaseMs = 300_000L)
        assertNull(fetcher.post("https://example.test/p", "x", "text/plain", mapOf("Referer" to "https://example.test/")))
        assertTrue(fetcher.backingOff("https://example.test/p"))
        assertNull(fetcher.post("https://example.test/p", "x", "text/plain"))
        assertEquals(1, http.calls.size)
        val slow = AirportFetcher(KeyedFake { delay(10_000); ok("{}") }, { now }, timeoutMs = 50)
        assertNull(slow.post("https://example.test/p", "x", "text/plain"))
    }

    @Test fun `keyed adapter sends its constant headers and parses the reply`() = runBlocking {
        val http = KeyedFake { ok(fixture("cvg-mobi.json")) }
        val fetcher = AirportFetcher(http, { 5L }, timeoutMs = 500)
        val wait = AirportAdapters.default(fetcher) { 5L }.getValue("CVG").fetch("CVG")
        assertEquals(1, http.calls.size)
        val call = http.calls.single()
        assertEquals("GET", call.method)
        assertEquals("https://api.cvgairport.mobi/checkpoints/CVG", call.url)
        assertEquals("100", call.headers["Api-Version"])
        assertTrue(call.headers["Api-Key"]!!.length >= 16)
        assertEquals("CVG", wait!!.airport)
        assertEquals(2, wait.checkpoints.size)
    }

    @Test fun `tpe posts the taipei date computed from the given clock`() = runBlocking {
        val http = KeyedFake { ok(fixture("tpe-adip.json")) }
        val clock = { 1_795_984_200_000L } // 2026-11-29T20:30Z = 2026-11-30 in Taipei
        val fetcher = AirportFetcher(http, clock, timeoutMs = 500)
        val wait = AirportAdapters.default(fetcher, clock).getValue("TPE").fetch("TPE")
        val call = http.calls.single()
        assertEquals("POST", call.method)
        assertEquals("{\"date\":\"2026-11-30\"}", call.body)
        assertEquals("application/json", call.contentType)
        assertEquals(2, wait!!.checkpoints.size)
    }

    @Test fun `pa posts the compressed body with the airport referer`() = runBlocking {
        val http = KeyedFake { ok(fixture("pa-graphql.json")) }
        val fetcher = AirportFetcher(http, { 5L }, timeoutMs = 500)
        val adapters = AirportAdapters.default(fetcher) { 5L }
        val wait = adapters.getValue("JFK").fetch("JFK")
        val call = http.calls.single()
        assertEquals("POST", call.method)
        assertEquals("https://www.jfkairport.com/api/graphql", call.url)
        assertEquals("text/plain", call.contentType)
        assertEquals("https://www.jfkairport.com/", call.headers["Referer"])
        assertEquals(fixture("pa-body.txt").trim(), call.body)
        assertEquals(9, wait!!.checkpoints.size)
        assertTrue(adapters.getValue("LGA").fetch("LGA") != null)
        assertEquals("https://www.laguardiaairport.com/", http.calls[1].headers["Referer"])
    }

    // ---- mobi family ----

    @Test fun `dfw fixture rows are closed checkpoints with no minutes`() {
        val list = MobiParser.parse(fixture("dfw-mobi.json"))
        assertEquals(14, list.size)
        assertTrue(list.all { it.status == CheckpointStatus.CLOSED && !it.hasMinutes })
        assertEquals(listOf("A21", "A21 Priority", "A21 PreCheck"), list.take(3).map { it.name })
        assertEquals(CheckpointKind.SECURITY, list[0].kind)
        assertEquals(CheckpointKind.SECURITY_PRECHECK, list[2].kind)
    }

    @Test fun `mobi open rows read seconds rounded up and prefer the range`() {
        val body = """{"data":{"wait_times":[
            {"name":"A21","lane":"General","isOpen":true,"isDisplayable":true,"waitSeconds":724,"minWaitSeconds":null,"maxWaitSeconds":null},
            {"name":"A21","lane":"TSA Pre","isOpen":true,"isDisplayable":true,"waitSeconds":61,"minWaitSeconds":600,"maxWaitSeconds":1200}
        ]}}"""
        val list = MobiParser.parse(body)
        assertEquals(2, list.size)
        assertEquals(13 to 13, list[0].minMinutes to list[0].maxMinutes)
        assertEquals(CheckpointStatus.OPEN, list[0].status)
        assertEquals("A21 PreCheck", list[1].name)
        assertEquals(CheckpointKind.SECURITY_PRECHECK, list[1].kind)
        assertEquals(10 to 20, list[1].minMinutes to list[1].maxMinutes)
    }

    @Test fun `cvg fixture gives two closed lanes`() {
        val list = MobiParser.parse(fixture("cvg-mobi.json"))
        assertEquals(2, list.size)
        assertEquals("General CVG checkpoint", list[0].name)
        assertEquals(CheckpointKind.SECURITY, list[0].kind)
        assertEquals("TSA-Pre CVG checkpoint", list[1].name)
        assertEquals(CheckpointKind.SECURITY_PRECHECK, list[1].kind)
        assertTrue(list.all { it.status == CheckpointStatus.CLOSED && !it.hasMinutes })
    }

    @Test fun `clt and mco saved replies parse with the same parser`() {
        val clt = MobiParser.parse(fixture("clt-mobi.json"))
        assertEquals(4, clt.size) // the two isDisplayable=false ghost rows are skipped
        val c1 = clt.first { it.name == "Checkpoint 1" }
        assertEquals(10 to 20, c1.minMinutes to c1.maxMinutes)
        assertEquals(CheckpointStatus.OPEN, c1.status)
        assertEquals(CheckpointStatus.CLOSED, clt.first { it.name == "Checkpoint 2" }.status)
        val pre = clt.first { it.name == "Checkpoint 2 PreCheck" }
        assertEquals(CheckpointKind.SECURITY_PRECHECK, pre.kind)
        assertEquals(0 to 9, pre.minMinutes to pre.maxMinutes)

        val mco = MobiParser.parse(fixture("mco-mobi.json"))
        assertEquals(6, mco.size)
        val south = mco.first { it.name == "South Standard" }
        assertEquals(12 to 15, south.minMinutes to south.maxMinutes)
        val southPre = mco.first { it.name == "South PreCheck" }
        assertEquals(CheckpointKind.SECURITY_PRECHECK, southPre.kind)
        assertEquals(4 to 8, southPre.minMinutes to southPre.maxMinutes)
    }

    // ---- pit / mia / lhr / ist / tpe / pa parsers ----

    @Test fun `pit fixture is three closed queues with clear skipped`() {
        val list = PitParser.parse(fixture("pit-acaa.json"))
        assertEquals(listOf("Priority", "Standard", "PreCheck"), list.map { it.name })
        assertTrue(list.all { it.status == CheckpointStatus.CLOSED && !it.hasMinutes })
        assertEquals(CheckpointKind.SECURITY_PRECHECK, list[2].kind)
        val open = PitParser.parse(
            """[{"queueName":"Standard","status":"Open","waitTime":7},{"queueName":"PreCheck","status":"Open","waitTime":3},{"queueName":"Priority","status":"Closed","waitTime":0}]""",
        )
        assertEquals(7 to 7, open[0].minMinutes to open[0].maxMinutes)
        assertEquals(3 to 3, open[1].minMinutes to open[1].maxMinutes)
        assertEquals(CheckpointStatus.CLOSED, open[2].status)
    }

    @Test fun `mia keeps only todays open queues`() {
        val list = MiaParser.parse(fixture("mia-sita.json"))
        assertEquals(listOf("2 General", "2 Priority", "9 General", "9 Priority"), list.map { it.name })
        assertTrue(list.all { it.status == CheckpointStatus.OPEN && it.minMinutes == 1 && it.maxMinutes == 3 })
        assertTrue(list.all { it.kind == CheckpointKind.SECURITY })
    }

    @Test fun `lhr reads terminal ranges and skips stale rows`() {
        val list = LhrParser.parse(fixture("lhr-heathrow.json"))
        assertEquals(8, list.size)
        assertEquals(
            listOf(
                "Terminal 2 Connections", "Terminal 2", "Terminal 3", "Terminal 3 Connections",
                "Terminal 4", "Terminal 4 Connections", "Terminal 5 North", "Terminal 5 South",
            ),
            list.map { it.name },
        )
        assertTrue(list.all { it.minMinutes == 0 && it.maxMinutes == 5 && it.status == CheckpointStatus.OPEN })
        val stale = LhrParser.parse(
            """[{"isDataStale":true,"checkpointFacility":{"terminalFacility":{"code":"2"},"checkpointFacilityType":{"code":"securityStandard"}},"queueMeasurements":[{"name":"maximumWaitTime","value":9}]}]""",
        )
        assertTrue(stale.isEmpty())
        val ranged = LhrParser.parse(
            """[{"isDataStale":false,"checkpointFacility":{"terminalFacility":{"code":"3"},"checkpointFacilityType":{"code":"securityConnections"}},"waitTimeRangeMinutes":"10-15","queueMeasurements":[{"name":"minimumWaitTime","value":10},{"name":"maximumWaitTime","value":15}]}]""",
        )
        assertEquals("Terminal 3 Connections", ranged.single().name)
        assertEquals(10 to 15, ranged.single().minMinutes to ranged.single().maxMinutes)
    }

    @Test fun `lhr fallback range is anchored and bounded`() {
        val oversized = LhrParser.parse(
            """[{"isDataStale":false,"checkpointFacility":{"terminalFacility":{"code":"3"},"checkpointFacilityType":{"code":"securityStandard"}},"waitTimeRangeMinutes":"10-2000","queueMeasurements":[]}]""",
        )
        assertTrue(oversized.single().minMinutes == null && oversized.single().maxMinutes == null)
        val huge = LhrParser.parse(
            """[{"isDataStale":false,"checkpointFacility":{"terminalFacility":{"code":"3"},"checkpointFacilityType":{"code":"securityStandard"}},"waitTimeRangeMinutes":"99999999999999999999-20","queueMeasurements":[]}]""",
        )
        assertTrue(huge.single().minMinutes == null && huge.single().maxMinutes == null)
        val okRange = LhrParser.parse(
            """[{"isDataStale":false,"checkpointFacility":{"terminalFacility":{"code":"3"},"checkpointFacilityType":{"code":"securityStandard"}},"waitTimeRangeMinutes":"10-15","queueMeasurements":[]}]""",
        )
        assertEquals(10 to 15, okRange.single().minMinutes to okRange.single().maxMinutes)
    }

    @Test fun `ist reads the three entrance figures`() {
        val list = IstParser.parse(fixture("ist-umbraco.json"))
        assertEquals(3, list.size)
        assertEquals("Entrance 4 Security", list[0].name)
        assertEquals(3, list[0].minMinutes)
        assertEquals("Entrance 4 Passport", list[1].name)
        assertEquals(CheckpointKind.PASSPORT, list[1].kind)
        assertEquals(5, list[1].minMinutes)
        assertEquals("Entrance 1 Domestic", list[2].name)
        assertEquals(2, list[2].minMinutes)
    }

    @Test fun `tpe reads one average per terminal`() {
        val list = TpeParser.parse(fixture("tpe-adip.json"))
        assertEquals(listOf("Terminal 1", "Terminal 2"), list.map { it.name })
        assertEquals(14, list[0].minMinutes)
        assertEquals(10, list[1].minMinutes)
        assertTrue(list.all { it.status == CheckpointStatus.OPEN && it.kind == CheckpointKind.SECURITY })
    }

    @Test fun `taipei date is utc plus eight from the given clock`() {
        assertEquals("2026-11-30", taipeiDate(1_795_984_200_000L)) // 2026-11-29T20:30Z
        assertEquals("2026-11-29", taipeiDate(1_795_967_999_000L)) // 2026-11-29T15:59:59Z
        assertEquals("2026-11-30", taipeiDate(1_795_968_000_000L)) // 2026-11-29T16:00:00Z
        assertEquals("2026-01-01", taipeiDate(1_767_225_600_000L)) // 2026-01-01T00:00Z
    }

    @Test fun `pa fixture gives per terminal minutes and closed rows`() {
        val list = PaParser.parse(fixture("pa-graphql.json"))
        assertEquals(9, list.size)
        val t4 = list.first { it.name == "Terminal 4" && it.kind == CheckpointKind.SECURITY }
        assertEquals(34, t4.minMinutes)
        val t1pre = list.first { it.name == "Terminal 1" && it.kind == CheckpointKind.SECURITY_PRECHECK }
        assertEquals(3, t1pre.minMinutes)
        val t5 = list.filter { it.name == "Terminal 5" }
        assertTrue(t5.all { it.status == CheckpointStatus.OPEN && !it.hasMinutes }) // "No Wait": open, figure unavailable
        val lga = PaParser.parse(fixture("pa-lga.json"))
        assertEquals(4, lga.size)
        assertTrue(lga.filter { it.name == "Terminal B" }.all { it.status == CheckpointStatus.CLOSED && !it.hasMinutes })
        assertEquals(1, lga.first { it.name == "Terminal C" }.minMinutes)
        val ewr = PaParser.parse(fixture("pa-ewr.json"))
        assertEquals(10, ewr.size)
        assertEquals("Terminal B Gates 40-49", ewr.first { it.minMinutes == 5 && it.kind == CheckpointKind.SECURITY }.name)
        assertEquals(45, ewr.first { it.name == "Terminal C" && it.kind == CheckpointKind.SECURITY }.minMinutes)
    }

    @Test fun `lz string compressor reproduces the stored port authority body`() {
        assertEquals(fixture("pa-body.txt").trim(), PaGraphql.body("JFK"))
        assertTrue(PaGraphql.body("LGA").startsWith("N4Ig9gDgpgTghgFwJZgHYDk4FsogFwgDiUC"))
        assertTrue(PaGraphql.body("LGA") != PaGraphql.body("JFK"))
        assertEquals("", LzString.compressToEncodedURIComponent(""))
    }

    @Test fun `lz string encoded uri component never pads`() {
        assertEquals("IZA", LzString.compressToEncodedURIComponent("a"))
        assertFalse(LzString.compressToEncodedURIComponent("a").contains("="))
        assertFalse(LzString.compressToEncodedURIComponent("hello world").contains("="))
        assertFalse(PaGraphql.body("JFK").contains("="))
    }

    @Test fun `mia stalled feed gives no live waits`() = runBlocking {
        val stalled = """{"current":[
            {"localTime":"2023-05-01T12:00:00-04:00","time":"2023-05-01T16:00:00Z","queueName":"2 General","status":"Open","projectedMinWaitMinutes":5,"projectedMaxWaitMinutes":10},
            {"localTime":"2023-05-01T12:00:00-04:00","time":"2023-05-01T16:00:00Z","queueName":"2 Priority","status":"Open","projectedMinWaitMinutes":1,"projectedMaxWaitMinutes":3}
        ]}"""
        // Old code reads the newest (and only) date as today and emits both rows as OPEN.
        val clock = { 1_796_014_800_000L } // 2026-11-30T05:00Z, ~2.5 years after the rows
        val http = KeyedFake { ok(stalled) }
        val fetcher = AirportFetcher(http, clock, timeoutMs = 500)
        val wait = AirportAdapters.default(fetcher, clock).getValue("MIA").fetch("MIA")
        assertNull(wait)
    }

    @Test fun `lhr closed range is closed not unknown`() {
        val closed = LhrParser.parse(
            """[{"isDataStale":false,"checkpointFacility":{"terminalFacility":{"code":"2"},"checkpointFacilityType":{"code":"securityStandard"}},"queueMeasurements":[{"name":"minimumWaitTime","value":-1}],"waitTimeRangeMinutes":"Closed"}]""",
        )
        assertEquals(1, closed.size)
        assertEquals(CheckpointStatus.CLOSED, closed.single().status)
        assertTrue(!closed.single().hasMinutes)
    }

    @Test fun `lhr only minus one is zero and lone minimum is dropped`() {
        val bad = LhrParser.parse(
            """[{"isDataStale":false,"checkpointFacility":{"terminalFacility":{"code":"3"},"checkpointFacilityType":{"code":"securityStandard"}},"queueMeasurements":[{"name":"minimumWaitTime","value":-999}],"waitTimeRangeMinutes":""}]""",
        )
        assertTrue(bad.single().minMinutes == null && bad.single().maxMinutes == null)
        assertEquals(CheckpointStatus.UNKNOWN, bad.single().status)
        val loneMinusOne = LhrParser.parse(
            """[{"isDataStale":false,"checkpointFacility":{"terminalFacility":{"code":"3"},"checkpointFacilityType":{"code":"securityStandard"}},"queueMeasurements":[{"name":"minimumWaitTime","value":-1}],"waitTimeRangeMinutes":""}]""",
        )
        assertTrue(loneMinusOne.single().minMinutes == null && loneMinusOne.single().maxMinutes == null)
        assertEquals(CheckpointStatus.UNKNOWN, loneMinusOne.single().status)
    }

    @Test fun `mobi minus one pair falls back to wait seconds`() {
        val list = MobiParser.parse(
            """{"data":{"wait_times":[{"name":"A","isOpen":true,"minWaitSeconds":-1,"maxWaitSeconds":-1,"waitSeconds":300}]}}""",
        )
        assertEquals(5 to 5, list.single().minMinutes to list.single().maxMinutes)
        assertEquals(CheckpointStatus.OPEN, list.single().status)
    }

    @Test fun `mobi single minimum is kept`() {
        val list = MobiParser.parse(
            """{"data":{"wait_times":[{"name":"A","isOpen":true,"minWaitSeconds":300}]}}""",
        )
        assertEquals(5 to 5, list.single().minMinutes to list.single().maxMinutes)
    }

    @Test fun `ist blank names do not duplicate the suffix`() {
        val list = IstParser.parse("""{"status":true,"result":{"gateWaitTime":10,"passQueueWaitTime":5,"domQueueWaitTime":3}}""")
        assertEquals(listOf("Security", "Passport control", "Domestic departures"), list.map { it.name })
    }

    @Test fun `pit unavailable with no figure is unknown`() {
        val list = PitParser.parse("""[{"queueName":"Standard","status":"Unavailable"},{"queueName":"Priority","status":"Open","waitTime":4}]""")
        assertEquals(CheckpointStatus.UNKNOWN, list[0].status)
        assertTrue(!list[0].hasMinutes)
        assertEquals(CheckpointStatus.OPEN, list[1].status)
        assertEquals(4 to 4, list[1].minMinutes to list[1].maxMinutes)
        val missing = PitParser.parse("""[{"queueName":"Standard","waitTime":null}]""")
        assertEquals(CheckpointStatus.UNKNOWN, missing.single().status)
    }

    @Test fun `turkish locale keeps priority and ist code`() = runBlocking {
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            val rows = PitParser.parse("""[{"queueName":"PRIORITY","status":"Open","waitTime":4}]""")
            assertEquals(1, rows.size)
            assertEquals("Priority", rows.single().name)
            val http = KeyedFake { ok(fixture("ist-umbraco.json")) }
            val fetcher = AirportFetcher(http, { 5L }, timeoutMs = 500)
            val wait = AirportAdapters.default(fetcher) { 5L }.getValue("IST").fetch("ist")
            assertEquals("IST", wait!!.airport)
        } finally {
            Locale.setDefault(prev)
        }
    }

    // ---- every parser survives garbage ----

    @Test fun `garbage and empty replies give empty lists`() {
        for (body in listOf("", "not json", "<html>404</html>", "[]", "{}")) {
            assertTrue(MobiParser.parse(body).isEmpty())
            assertTrue(PitParser.parse(body).isEmpty())
            assertTrue(MiaParser.parse(body).isEmpty())
            assertTrue(LhrParser.parse(body).isEmpty())
            assertTrue(IstParser.parse(body).isEmpty())
            assertTrue(TpeParser.parse(body).isEmpty())
            assertTrue(PaParser.parse(body).isEmpty())
        }
    }

    @Test fun `the registry now covers the keyed airports`() {
        val adapters = AirportAdapters.default()
        for (code in listOf("DFW", "CVG", "PIT", "MIA", "LHR", "IST", "TPE", "JFK", "LGA", "EWR")) {
            assertTrue(code, code in adapters)
        }
        assertTrue(adapters.size >= 33)
    }
}
