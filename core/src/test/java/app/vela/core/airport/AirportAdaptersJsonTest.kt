package app.vela.core.airport

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun jsonFixture(name: String): String =
    checkNotNull(AirportAdaptersJsonTest::class.java.getResource("/airport/$name")) { "missing fixture $name" }.readText()

class AirportAdaptersJsonTest {
    private val keys = listOf("DFW", "CVG", "PIT", "MIA", "CLT", "MCO", "IAH", "HOU", "DEN", "LAS", "CHS").associateWith { "test-key-0123456789" }
    init { AirportKeys.read = { keys } }

    private class Clock(var now: Long = 1_000_000L) : () -> Long {
        override fun invoke() = now
    }

    private class Fake(val answer: suspend (String) -> AirportHttpReply?) : AirportHttp {
        val urls = ArrayList<String>()
        override suspend fun get(url: String): AirportHttpReply? {
            urls += url
            return answer(url)
        }
    }

    private fun ok(body: String) = AirportHttpReply(200, body)

    private fun adaptersFor(http: AirportHttp, clock: Clock): Map<String, AirportAdapter> {
        val fetcher = AirportFetcher(http, clock, timeoutMs = 500)
        val map = LinkedHashMap<String, AirportAdapter>()
        registerJsonAirports(map, fetcher, clock)
        return map
    }

    // ---- ICN ----

    // ocrTm in the fixtures is 2026-11-30 13:52 KST; this is 14:00 KST the same day.
    private val icnNow = 1_796_014_800_000L

    @Test fun `icn merges two terminals into one checkpoint per gate`() {
        val list = IcnParser.parse(listOf(jsonFixture("icn_t1.json"), jsonFixture("icn_t2.json")), icnNow)
        assertEquals(8, list.size)
        val byName = list.associateBy { it.name }
        val gate3 = byName.getValue("Terminal 1 Gate 3")
        assertEquals(42 to 44, gate3.minMinutes to gate3.maxMinutes)
        assertEquals(CheckpointStatus.OPEN, gate3.status)
        assertEquals(CheckpointKind.SECURITY, gate3.kind)
        val gate2 = byName.getValue("Terminal 1 Gate 2")
        assertEquals(18 to 21, gate2.minMinutes to gate2.maxMinutes)
        val closed = byName.getValue("Terminal 1 Gate 1")
        assertEquals(CheckpointStatus.CLOSED, closed.status)
        assertTrue(!closed.hasMinutes)
        val t2gate1 = byName.getValue("Terminal 2 Gate 1")
        assertEquals(6 to 9, t2gate1.minMinutes to t2gate1.maxMinutes)
        assertEquals(CheckpointStatus.OPEN, t2gate1.status)
        assertEquals(6 to 7, byName.getValue("Terminal 2 Gate 2").let { it.minMinutes to it.maxMinutes })
    }

    @Test fun `icn skips a stale row`() {
        val fresh = """{"gateId":"DG1_E","tmnlId":"1","wtngTm":"10","gateStts":"OP","ocrTm":"20261130120000"}"""
        val stale = """{"gateId":"DG2_E","tmnlId":"1","wtngTm":"10","gateStts":"OP","ocrTm":"20261129120000"}"""
        val list = IcnParser.parse(listOf("[$fresh,$stale]"), icnNow)
        assertEquals(listOf("Terminal 1 Gate 1"), list.map { it.name })
    }

    @Test fun `icn garbage and empty give an empty list`() {
        assertTrue(IcnParser.parse(listOf("<html>not json</html>", ""), icnNow).isEmpty())
        assertTrue(IcnParser.parse(emptyList(), icnNow).isEmpty())
        assertTrue(IcnParser.parse(listOf(null, null), icnNow).isEmpty())
    }

    // ---- KAC ----

    @Test fun `kac averages read per gate area`() {
        val gmp = KacParser.parse(jsonFixture("kac_gmp.json"))
        assertEquals(4, gmp.size)
        assertEquals(listOf("Gate Area A", "Gate Area B", "Gate Area C", "Gate Area D"), gmp.map { it.name })
        assertTrue(gmp.all { it.kind == CheckpointKind.SECURITY && it.status == CheckpointStatus.OPEN })
        assertEquals(13 to 13, gmp[0].let { it.minMinutes to it.maxMinutes })
        assertEquals(23 to 23, gmp[3].let { it.minMinutes to it.maxMinutes })
        val pus = KacParser.parse(jsonFixture("kac_pus.json"))
        assertEquals(12 to 12, pus[0].let { it.minMinutes to it.maxMinutes })
        val cju = KacParser.parse(jsonFixture("kac_cju.json"))
        assertEquals(4, cju.size)
        assertEquals(24 to 24, cju[3].let { it.minMinutes to it.maxMinutes })
    }

    @Test fun `kac closed airport is one closed row`() {
        val body = """{"data":{"standbyAirportList":{"IATA_APCD":"GMP","OPR_STS_CD":"0","STY_TCT_AVG_A":13}}}"""
        val list = KacParser.parse(body)
        assertEquals(1, list.size)
        assertEquals("Security", list[0].name)
        assertEquals(CheckpointStatus.CLOSED, list[0].status)
        assertTrue(!list[0].hasMinutes)
    }

    @Test fun `kac garbage gives an empty list`() {
        assertTrue(KacParser.parse("<html>nope</html>").isEmpty())
        assertTrue(KacParser.parse("").isEmpty())
        assertTrue(KacParser.parse(null).isEmpty())
    }

    // ---- ATL ----

    private fun atlBody(label: String, inner: String): String =
        """{"checkpoint":"x","html":"<div aria-label=\"$label\">$inner</div>"}"""

    @Test fun `atl reads the real main gauge and skips figureless gauges`() {
        val bodies = listOf(
            jsonFixture("atl_main.json"),
            atlBody("South: 5 Min", "5 Min"),
            atlBody("North: 4 min", "4 min"),
            """{"checkpoint":"lower_north","html":"<div>no gauge yet</div>"}""",
            atlBody("International: Closed", "Closed"),
        )
        val list = AtlParser.parse(bodies)
        assertEquals(3, list.size)
        assertEquals("Main", list[0].name)
        assertEquals(0 to 0, list[0].let { it.minMinutes to it.maxMinutes })
        assertEquals(CheckpointStatus.OPEN, list[0].status)
        assertEquals("South", list[1].name)
        assertEquals(5 to 5, list[1].let { it.minMinutes to it.maxMinutes })
        assertEquals("International Main", list[2].name)
        assertEquals(CheckpointStatus.CLOSED, list[2].status)
        assertTrue(list.all { it.kind == CheckpointKind.SECURITY })
    }

    @Test fun `atl garbage gives an empty list`() {
        assertTrue(AtlParser.parse(listOf("<html>nope</html>", "", null, null, null)).isEmpty())
        assertTrue(AtlParser.parse(emptyList()).isEmpty())
    }

    @Test fun `atl single quoted aria label and oversized figure`() {
        val single = """{"checkpoint":"main","html":"<div aria-label='Main: 7 Min'>7 Min</div>"}"""
        val list = AtlParser.parse(listOf(single, null, null, null, null))
        assertEquals(1, list.size)
        assertEquals("Main", list[0].name)
        assertEquals(7 to 7, list[0].minMinutes to list[0].maxMinutes)
        val oversized = """{"checkpoint":"main","html":"<div aria-label=\"Main: 1500 Min\">1500 Min</div>"}"""
        assertTrue(AtlParser.parse(listOf(oversized, null, null, null, null)).isEmpty())
        val negative = """{"checkpoint":"main","html":"<div aria-label=\"Main: -5 Min\">-5 Min</div>"}"""
        assertTrue(AtlParser.parse(listOf(negative, null, null, null, null)).isEmpty())
    }

    // ---- LAS ----

    // Fixture timestamps are 2026-11-29 ~04:27 UTC; this is a minute later.
    private val lasNow = 1_795_956_500_000L

    private fun lasBodies(): List<String?> {
        val bundle = Json.parseToJsonElement(jsonFixture("las.json")) as JsonObject
        return listOf(bundle["init"].toString()) + LasParser.JOURNEY_IDS.map { bundle[it].toString() }
    }

    @Test fun `las rounds floats as the widget prints them per journey and lane`() {
        val list = LasParser.parse(lasBodies(), lasNow)
        assertEquals(8, list.size)
        val byName = list.associateBy { it.name }
        assertEquals(4 to 4, byName.getValue("T1 - A/B Gates Standard").let { it.minMinutes to it.maxMinutes })
        assertEquals(4 to 4, byName.getValue("T1 - A/B Gates PreCheck").let { it.minMinutes to it.maxMinutes })
        assertEquals(CheckpointKind.SECURITY_PRECHECK, byName.getValue("T1 - A/B Gates PreCheck").kind)
        assertEquals(2 to 2, byName.getValue("T1 - C Gates Standard").let { it.minMinutes to it.maxMinutes })
        assertEquals(4 to 4, byName.getValue("T1 - C/D Gates Standard").let { it.minMinutes to it.maxMinutes })
        assertEquals(4 to 4, byName.getValue("T1 - C/D Gates PreCheck").let { it.minMinutes to it.maxMinutes })
        assertEquals(7 to 7, byName.getValue("T3 - D/E Gates Standard").let { it.minMinutes to it.maxMinutes })
        assertEquals(4 to 4, byName.getValue("T3 - D/E Gates PreCheck").let { it.minMinutes to it.maxMinutes })
        assertTrue(list.all { it.status == CheckpointStatus.OPEN })
    }

    @Test fun `las closed journey is two closed rows`() {
        val closed = """[{"result":{"data":{"paths":{
            "standard":{"name":"Standard","open":false,"waitTime":{"timestamp":1795956420000,"value":3.6}},
            "precheck":{"name":"TSA PreCheck","open":false,"waitTime":{"timestamp":1795956420000,"value":3.6}}}}}}]"""
        val bodies = mutableListOf<String?>(lasBodies()[0], closed, null, null, null)
        val list = LasParser.parse(bodies, lasNow)
        assertEquals(2, list.size)
        assertTrue(list.all { it.status == CheckpointStatus.CLOSED && !it.hasMinutes })
        assertEquals("T1 - A/B Gates Standard", list[0].name)
        assertEquals(CheckpointKind.SECURITY_PRECHECK, list[1].kind)
    }

    @Test fun `las stale update is skipped`() {
        val stale = """[{"result":{"data":{"paths":{
            "standard":{"name":"Standard","open":true,"waitTime":{"timestamp":1795956420000,"value":3.6}},
            "precheck":{"name":"TSA PreCheck","open":true,"waitTime":{"timestamp":1795956420000,"value":3.6}}}}}}]"""
        val list = LasParser.parse(listOf(lasBodies()[0], stale, null, null, null), lasNow + 7 * 60 * 60 * 1000L)
        assertTrue(list.isEmpty())
    }

    @Test fun `las garbage gives an empty list`() {
        assertTrue(LasParser.parse(listOf("<html>nope</html>", "", null, null, null), lasNow).isEmpty())
        assertTrue(LasParser.parse(emptyList(), lasNow).isEmpty())
    }

    @Test fun `las init url matches the verified exact url`() {
        assertEquals(
            "https://embed.zensors.live/api/embeddable-widget/trpc/waitTimeExplorer.init?batch=1&input=" +
                "%7B%220%22%3A%20%7B%22slug%22%3A%20%22t1LQGTAPA%22%2C%20%22domainSlug%22%3A%20%22LAS%22%2C%20" +
                "%22token%22%3A%20%22test-key-0123456789%22%7D%7D",
            LasParser.initUrl(),
        )
    }

    // ---- adapter wiring ----

    @Test fun `icn fetch uses two terminal calls`() = runBlocking {
        val t1 = jsonFixture("icn_t1.json")
        val t2 = jsonFixture("icn_t2.json")
        val clock = Clock(icnNow)
        val http = Fake { url -> ok(if ("tmnlId=2" in url) t2 else t1) }
        val wait = adaptersFor(http, clock)["ICN"]!!.fetch("ICN")
        assertEquals(2, http.urls.size)
        assertEquals(8, wait!!.checkpoints.size)
        assertEquals("airport.kr", wait.source)
        assertEquals(icnNow, wait.fetchedAtMs)
    }

    @Test fun `kac fetch uses one call per airport`() = runBlocking {
        val clock = Clock()
        val http = Fake { url ->
            ok(jsonFixture(if ("A1102" in url) "kac_pus.json" else "kac_gmp.json"))
        }
        val adapters = adaptersFor(http, clock)
        val gmp = adapters["GMP"]!!.fetch("gmp")
        assertTrue("A1101" in http.urls.single())
        assertEquals(4, gmp!!.checkpoints.size)
        val pus = adapters["PUS"]!!.fetch("PUS")
        assertEquals(2, http.urls.size)
        assertTrue("A1102" in http.urls.last())
        assertEquals(12, pus!!.checkpoints[0].minMinutes)
    }

    @Test fun `atl fetch uses five checkpoint calls`() = runBlocking {
        val clock = Clock()
        val http = Fake { url ->
            val id = url.substringAfterLast('/')
            ok(atlBody("${AtlParser.displayName(id)}: 1 Min", "1 Min"))
        }
        val wait = adaptersFor(http, clock)["ATL"]!!.fetch("ATL")
        assertEquals(5, http.urls.size)
        assertEquals(5, wait!!.checkpoints.size)
        assertTrue(wait.checkpoints.all { it.minMinutes == 1 })
    }

    @Test fun `las fetch uses init plus four journey calls`() = runBlocking {
        val clock = Clock(lasNow)
        val bodies = lasBodies()
        val http = Fake { url ->
            val i = if ("init" in url) 0 else LasParser.JOURNEY_IDS.indexOfFirst { id -> "journey" in url && id in url } + 1
            ok(checkNotNull(bodies.getOrNull(i)) { "unexpected url $url" })
        }
        val wait = adaptersFor(http, clock)["LAS"]!!.fetch("LAS")
        assertEquals(5, http.urls.size)
        assertEquals(8, wait!!.checkpoints.size)
        assertEquals("embed.zensors.live", wait.source)
    }

    @Test fun `an unsupported airport makes no request`() = runBlocking {
        val http = Fake { ok("{}") }
        val adapters = adaptersFor(http, Clock())
        assertNull(adapters["ICN"]!!.fetch("PHX"))
        assertNull(adapters["GMP"]!!.fetch("XXX"))
        assertTrue(http.urls.isEmpty())
    }

    @Test fun `all failed calls give null`() = runBlocking {
        val adapters = adaptersFor(Fake { null }, Clock())
        assertNull(adapters["ICN"]!!.fetch("ICN"))
        assertNull(adapters["GMP"]!!.fetch("GMP"))
        assertNull(adapters["ATL"]!!.fetch("ATL"))
        assertNull(adapters["LAS"]!!.fetch("LAS"))
    }

    @Test fun `a malformed reply is null never an exception`() = runBlocking {
        val adapters = adaptersFor(Fake { ok("<html>not json</html>") }, Clock())
        for (code in listOf("ICN", "GMP", "PUS", "CJU", "ATL", "LAS")) {
            assertNull(code, adapters[code]!!.fetch(code))
        }
    }

    // ---- identity ----

    @Test fun `the new airports resolve by name code and position`() {
        assertEquals("ICN", AirportIdentity.iataFor("Incheon International Airport", "Airport", 37.46, 126.44))
        assertEquals("GMP", AirportIdentity.iataFor("Gimpo International Airport", "Airport", 37.56, 126.79))
        assertEquals("PUS", AirportIdentity.iataFor("Gimhae International Airport", "Airport", 35.18, 128.94))
        assertEquals("CJU", AirportIdentity.iataFor("Jeju International Airport", "Airport", 33.51, 126.49))
        assertEquals("ATL", AirportIdentity.iataFor("Hartsfield-Jackson Atlanta International Airport", "Airport", 33.64, -84.43))
        assertEquals("LAS", AirportIdentity.iataFor("Harry Reid International Airport", "Airport", 36.08, -115.15))
        for (code in listOf("ICN", "GMP", "PUS", "CJU", "ATL", "LAS")) {
            assertEquals(code, AirportIdentity.registered(" $code ".lowercase()))
        }
    }
}
