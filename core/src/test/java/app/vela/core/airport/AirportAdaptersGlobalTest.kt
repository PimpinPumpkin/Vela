package app.vela.core.airport

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Locale

class AirportAdaptersGlobalTest {
    private val keys = listOf("DFW", "CVG", "PIT", "MIA", "CLT", "MCO", "IAH", "HOU", "DEN", "LAS", "CHS").associateWith { "test-key-0123456789" }
    init { AirportKeys.read = { keys } }

    private class RecordingHttp(val answer: suspend (String) -> AirportHttpReply?) : AirportHttp {
        data class Call(val method: String, val url: String, val headers: Map<String, String>)
        val calls = ArrayList<Call>()
        override suspend fun get(url: String): AirportHttpReply? = get(url, emptyMap())
        override suspend fun get(url: String, headers: Map<String, String>): AirportHttpReply? {
            calls += Call("GET", url, headers)
            return answer(url)
        }
    }

    private fun ok(body: String) = AirportHttpReply(200, body)
    private fun fx(name: String): String = airportFixture(name)

    // ---- US keyed and JSON sources ----

    @Test fun `houston mobi keeps security precheck and fis passport rows`() {
        val hou = MobiParser.parse(fx("hou-mobi.json"))
        assertEquals(3, hou.size)
        val main = hou.first { it.name == "HOU Checkpoint" }
        assertEquals(CheckpointKind.SECURITY, main.kind)
        assertEquals(6 to 6, main.minMinutes to main.maxMinutes)
        val pre = hou.first { it.name == "HOU PreCheck" }
        assertEquals(CheckpointKind.SECURITY_PRECHECK, pre.kind)
        assertEquals(7 to 7, pre.minMinutes to pre.maxMinutes)
        val fis = hou.first { it.kind == CheckpointKind.PASSPORT }
        assertEquals(5 to 5, fis.minMinutes to fis.maxMinutes)

        val iah = MobiParser.parse(fx("iah-mobi.json"))
        assertTrue(iah.isNotEmpty())
        assertTrue(iah.any { it.kind == CheckpointKind.SECURITY && it.status == CheckpointStatus.OPEN })
        assertTrue(iah.any { it.kind == CheckpointKind.SECURITY_PRECHECK })
    }

    @Test fun `mwaa reads dca terminals precheck and iad closed opens text`() {
        val dca = MwaaParser.parse(fx("dca-mwaa.json"))
        assertEquals(5, dca.size)
        val t1 = dca.first { it.name == "Terminal 1" }
        assertEquals(0 to 5, t1.minMinutes to t1.maxMinutes)
        assertEquals("A Gates", t1.serves)
        assertEquals(CheckpointStatus.OPEN, t1.status)
        val t2sPre = dca.first { it.name == "Terminal 2 South PreCheck" }
        assertEquals(CheckpointKind.SECURITY_PRECHECK, t2sPre.kind)
        assertEquals(0 to 5, t2sPre.minMinutes to t2sPre.maxMinutes)

        val iad = MwaaParser.parse(fx("iad-mwaa.json"))
        assertEquals(1, iad.size)
        assertEquals("Main Security", iad[0].name)
        assertEquals(CheckpointStatus.CLOSED, iad[0].status)
        assertFalse(iad[0].hasMinutes)
    }

    @Test fun `denver reads visible lanes hours and closed checkpoints and skips hidden clear lanes`() {
        val list = DenParser.parse(fx("den-fruition.json"))
        assertEquals(5, list.size)
        val eastStd = list.first { it.name == "East Security Standard" }
        assertEquals(17 to 21, eastStd.minMinutes to eastStd.maxMinutes)
        assertEquals("Level 6, East Side", eastStd.serves)
        assertEquals("3:00 a.m. - 8:00 p.m.", eastStd.hours)
        assertEquals(CheckpointKind.SECURITY, eastStd.kind)
        val eastPre = list.first { it.name == "East Security PreCheck" }
        assertEquals(1 to 5, eastPre.minMinutes to eastPre.maxMinutes)
        assertEquals(CheckpointKind.SECURITY_PRECHECK, eastPre.kind)
        val north = list.first { it.name == "North Security Standard" }
        assertEquals(CheckpointStatus.CLOSED, north.status)
        assertFalse(north.hasMinutes)
        assertTrue(list.none { it.name.contains("CLEAR", ignoreCase = true) })
    }

    @Test fun `philadelphia maps the eight zone ids with range bounds`() {
        val list = PhlParser.parse(fx("phl-metrics.json"))
        assertEquals(8, list.size)
        val byName = list.associateBy { it.name }
        assertEquals(4 to 9, byName.getValue("Terminal B").let { it.minMinutes to it.maxMinutes })
        assertEquals(10 to 15, byName.getValue("Terminal F").let { it.minMinutes to it.maxMinutes })
        val aePre = byName.getValue("Terminal A-East PreCheck")
        assertEquals(CheckpointKind.SECURITY_PRECHECK, aePre.kind)
        assertEquals(1 to 3, aePre.minMinutes to aePre.maxMinutes)
    }

    @Test fun `charleston zensors parses standard and precheck and rejects stale timestamps`() {
        val now = 1_796_664_800_000L
        val list = ChsParser.parse(fx("chs-zensors.json"), now)
        assertEquals(2, list.size)
        assertEquals("Standard", list[0].name)
        assertEquals(6 to 6, list[0].minMinutes to list[0].maxMinutes)
        assertEquals(CheckpointKind.SECURITY, list[0].kind)
        assertEquals("TSA PreCheck", list[1].name)
        assertEquals(5 to 5, list[1].minMinutes to list[1].maxMinutes)
        assertEquals(CheckpointKind.SECURITY_PRECHECK, list[1].kind)
        assertTrue(ChsParser.parse(fx("chs-zensors.json"), now + 7 * 60 * 60 * 1000L).isEmpty())
    }

    @Test fun `gsp reads less than ten minutes`() {
        val list = GspParser.parse(fx("gsp-status.json"))
        assertEquals(1, list.size)
        assertEquals(0 to 10, list[0].minMinutes to list[0].maxMinutes)
        assertEquals(CheckpointStatus.OPEN, list[0].status)
    }

    // ---- US HTML sources ----

    @Test fun `bna bwi msp mht and cmh html parsers read live captures`() {
        val bna = BnaParser.parse(fx("bna-html.html"))
        assertEquals(1, bna.size)
        assertEquals(0 to 10, bna[0].minMinutes to bna[0].maxMinutes)

        val bwi = BwiParser.parse(fx("bwi-html.html"))
        assertEquals(12, bwi.size)
        assertEquals(CheckpointStatus.CLOSED, bwi.first { it.name == "Checkpoint A" }.status)
        val c = bwi.first { it.name == "Checkpoint C" }
        assertEquals(1 to 1, c.minMinutes to c.maxMinutes)
        assertEquals(CheckpointStatus.OPEN, c.status)
        assertEquals(CheckpointKind.SECURITY_PRECHECK, bwi.first { it.name == "Checkpoint C PreCheck" }.kind)

        val msp = MspParser.parse(fx("msp-html.html"))
        assertEquals(4, msp.size)
        assertEquals(0 to 5, msp[0].minMinutes to msp[0].maxMinutes)
        assertEquals("Terminal 1", msp[0].serves)
        val t2c2 = msp.first { it.name == "T2 Checkpoint 2" }
        assertEquals(CheckpointKind.SECURITY_PRECHECK, t2c2.kind)
        assertEquals("Terminal 2", t2c2.serves)

        val mht = MhtParser.parse(fx("mht-html.html"))
        assertEquals(2, mht.size)
        assertEquals(0 to 5, mht[0].minMinutes to mht[0].maxMinutes)
        assertEquals(CheckpointKind.SECURITY_PRECHECK, mht[1].kind)
        assertEquals(0 to 5, mht[1].minMinutes to mht[1].maxMinutes)

        val cmh = CmhParser.parse(fx("cmh-html.html"))
        assertEquals(1, cmh.size)
        assertEquals(4 to 4, cmh[0].minMinutes to cmh[0].maxMinutes)
        assertEquals("Estimate", cmh[0].note)
    }

    // ---- Europe sources ----

    @Test fun `germany ber dus muc and cgn parse live fixtures cleanly`() {
        val ber = BerParser.parse(fx("ber-apls.json"))
        assertEquals(5, ber.size)
        val t1c1 = ber.first { it.name == "Terminal 1 Checkpoint 1" }
        assertEquals(1 to 6, t1c1.minMinutes to t1c1.maxMinutes)
        assertEquals(CheckpointStatus.OPEN, t1c1.status)
        val t1c2 = ber.first { it.name == "Terminal 1 Checkpoint 2" }
        assertEquals(CheckpointStatus.CLOSED, t1c2.status)
        assertFalse(t1c2.hasMinutes)
        val t2 = ber.first { it.name == "Terminal 2" }
        assertEquals(5 to 10, t2.minMinutes to t2.maxMinutes)

        val dus = DusParser.parse(fx("dus-waiting.json"))
        assertEquals(listOf("Security A", "Security B", "Security C"), dus.map { it.name })
        assertEquals(listOf(0, 1, 8), dus.map { it.minMinutes })

        val muc = MucParser.parse(fx("muc-passngr.json"))
        assertTrue(muc.any { it.kind == CheckpointKind.SECURITY && it.status == CheckpointStatus.OPEN && it.minMinutes == 1 && it.maxMinutes == 3 })
        assertTrue(muc.any { it.kind == CheckpointKind.SECURITY && it.status == CheckpointStatus.CLOSED && !it.hasMinutes })
        assertTrue(muc.any { it.kind == CheckpointKind.PASSPORT && it.status == CheckpointStatus.OPEN })

        val cgn = CgnParser.parse(fx("cgn-html.html"))
        assertEquals(1, cgn.size)
        assertEquals(0 to 3, cgn[0].minMinutes to cgn[0].maxMinutes)
    }

    @Test fun `nordics swedavia avinor cph and finavia hel parse live fixtures`() {
        val arn = SwedaviaParser.parse(fx("arn-swedavia.json"))
        assertEquals(listOf("Terminal 2", "Terminal 5 F"), arn.map { it.name })
        assertEquals(0 to 5, arn[0].minMinutes to arn[0].maxMinutes)
        assertEquals(5 to 10, arn[1].minMinutes to arn[1].maxMinutes)
        val got = SwedaviaParser.parse(fx("got-swedavia.json"))
        assertEquals(1, got.size)
        assertEquals(1 to 10, got[0].minMinutes to got[0].maxMinutes)

        val osl = AvinorParser.parse(fx("osl-avinor.json"))
        assertEquals(6, osl.size)
        assertEquals(2 to 2, osl.first { it.name == "Security West" }.let { it.minMinutes to it.maxMinutes })
        assertEquals(2 to 2, osl.first { it.name == "Security East" }.let { it.minMinutes to it.maxMinutes })
        assertEquals(CheckpointKind.PASSPORT, osl.first { it.name == "Passport EU" }.kind)
        assertEquals(3 to 3, osl.first { it.name == "Passport EU" }.let { it.minMinutes to it.maxMinutes })
        assertEquals(CheckpointStatus.CLOSED, osl.first { it.name == "Passport Non-EU" }.status)
        val bgo = AvinorParser.parse(fx("bgo-avinor.json"))
        assertEquals(1, bgo.size)
        assertEquals("Security Terminal 3", bgo[0].name)
        assertEquals(2 to 2, bgo[0].minMinutes to bgo[0].maxMinutes)

        val cph = CphParser.parse(fx("cph-waiting.json"))
        assertEquals(listOf("Terminal 2", "Terminal 3"), cph.map { it.name })
        assertEquals(12 to 15, cph[0].minMinutes to cph[0].maxMinutes)

        val helNow = Instant.parse("2026-12-07T16:40:00Z").toEpochMilli() // 18:40 Helsinki time
        val hel = HelParser.parse(fx("hel-finavia.json"), helNow)
        assertEquals(1, hel.size)
        assertEquals(1 to 1, hel[0].minMinutes to hel[0].maxMinutes)
        assertEquals("Predicted", hel[0].note)
        assertTrue(HelParser.parse(fx("hel-finavia.json"), Instant.parse("2026-12-10T12:00:00Z").toEpochMilli()).isEmpty())
    }

    @Test fun `budapest luxembourg and rome fiumicino parse live fixtures`() {
        val bud = BudParser.parse(fx("bud-html.html"))
        assertEquals(4, bud.size)
        assertEquals(10 to 15, bud.first { it.name == "Terminal 2A Normal" }.let { it.minMinutes to it.maxMinutes })
        assertEquals(0 to 1, bud.first { it.name == "Terminal 2A Fast Track" }.let { it.minMinutes to it.maxMinutes })
        assertEquals(0 to 5, bud.first { it.name == "Terminal 2B Fast Track" }.let { it.minMinutes to it.maxMinutes })

        val lux = LuxParser.parse(fx("lux-checkpoint.json"))
        assertEquals(listOf("Left Security", "Right Security"), lux.map { it.name })
        assertTrue(lux.all { it.minMinutes == 0 && it.maxMinutes == 5 && it.status == CheckpointStatus.OPEN })
        val luxEdge = LuxParser.parse("""{"checkpoints":[{"checkpointId":"E56","waitingTimeCategoryValue":8},{"checkpointId":"E57","waitingTimeCategoryValue":9}]}""")
        assertEquals(45 to null, luxEdge[0].minMinutes to luxEdge[0].maxMinutes)
        assertEquals(CheckpointStatus.CLOSED, luxEdge[1].status)

        val fco = FcoParser.parse(fx("fco-html.html"))
        assertEquals(listOf("Terminal 1", "Terminal 3"), fco.map { it.name })
        assertTrue(fco.all { it.minMinutes == 1 && it.maxMinutes == 1 && it.status == CheckpointStatus.OPEN })
    }

    // ---- Asia, Oceania and South America sources ----

    @Test fun `india hyd and blr japan hnd australia syd and colombia bog parse live fixtures`() {
        val hyd = HydParser.parse(fx("hyd-wait.json"))
        assertEquals(6, hyd.size) // 3 domestic + 1 deduped international + 1 emigration + 1 immigration
        assertEquals(0 to 5, hyd.first { it.name == "Domestic Zone 1" }.let { it.minMinutes to it.maxMinutes })
        assertEquals(6 to 10, hyd.first { it.kind == CheckpointKind.PASSPORT }.let { it.minMinutes to it.maxMinutes })

        val blr = BlrParser.parse(fx("blr-qms.json"))
        assertEquals(5, blr.size)
        assertEquals(2 to 2, blr.first { it.name == "Terminal 1 Domestic Left" }.let { it.minMinutes to it.maxMinutes })
        assertEquals(1 to 1, blr.first { it.name == "Terminal 1 Domestic Right" }.let { it.minMinutes to it.maxMinutes })
        assertEquals(2 to 2, blr.first { it.name == "Terminal 1 International" }.let { it.minMinutes to it.maxMinutes })
        assertEquals(CheckpointKind.PASSPORT, blr.first { it.name == "Terminal 1 Immigration" }.kind)

        val hndClosed = HndVacanParser.parse(fx("hnd-vacan.json"))
        assertEquals(4, hndClosed.size)
        assertTrue(hndClosed.all { it.status == CheckpointStatus.CLOSED && !it.hasMinutes })
        val hndOpen = HndVacanParser.parse("""[{"placeIdHash":"arZaoa93","status":{"state":"vacant","text":"Available"}},{"placeIdHash":"vrEkLdXV","status":{"state":"busy","text":"10-15 min"}}]""")
        assertEquals("low", hndOpen[0].note)
        assertEquals(WaitSeverity.GREEN, hndOpen[0].severity)
        assertEquals(10 to 15, hndOpen[1].minMinutes to hndOpen[1].maxMinutes)

        val syd = SydParser.parse(fx("syd-wait.json"))
        assertEquals(listOf("Terminal 1", "Terminal 2", "Terminal 3"), syd.map { it.name })
        assertTrue(syd.all { it.minMinutes == 0 && it.maxMinutes == 5 && it.status == CheckpointStatus.OPEN })
        val sydBusy = SydParser.parse("""[{"terminal":"Terminal 1","data":{"value":17}},{"terminal":"Terminal 2","data":{"value":135}}]""")
        assertEquals(15 to 20, sydBusy[0].minMinutes to sydBusy[0].maxMinutes)
        assertEquals(120 to null, sydBusy[1].minMinutes to sydBusy[1].maxMinutes)

        val bog = BogParser.parse(fx("bog-filas.json"))
        assertEquals(9, bog.size)
        assertEquals(5 to 5, bog.first { it.name == "Concourse C" }.let { it.minMinutes to it.maxMinutes })
        assertEquals(10 to 10, bog.first { it.name == "Concourse D" }.let { it.minMinutes to it.maxMinutes })
        assertEquals(30 to 30, bog.first { it.name == "Gates A/B Foreigners" }.let { it.minMinutes to it.maxMinutes })
        assertEquals(60 to 60, bog.first { it.name == "Immigration" && it.kind == CheckpointKind.PASSPORT }.let { it.minMinutes to it.maxMinutes })
    }

    @Test fun `korea kac adds tae and cjj codes`() {
        assertTrue("A1104" in checkNotNull(KacParser.urlFor("TAE")))
        assertTrue("A1106" in checkNotNull(KacParser.urlFor("CJJ")))
        val adapters = AirportAdapters.default()
        assertTrue("TAE" in adapters)
        assertTrue("CJJ" in adapters)
    }

    @Test fun `new adapters send required headers and survive garbage`() = runBlocking {
        val http = RecordingHttp { url ->
            when {
                "cltairport.mobi" in url -> ok(fx("clt-mobi.json"))
                "goaa.aero" in url -> ok(fx("mco-mobi.json"))
                "houstonairports.mobi" in url -> ok(fx("hou-mobi.json"))
                "flyfruition.com" in url -> ok(fx("den-fruition.json"))
                "dus.com" in url -> ok(fx("dus-waiting.json"))
                "bengaluruairport.com" in url -> ok(fx("blr-qms.json"))
                "eldorado.aero" in url -> ok(fx("bog-filas.json"))
                else -> ok("<html>garbage</html>")
            }
        }
        val fetcher = AirportFetcher(http, { 10_000L }, timeoutMs = 500)
        val adapters = AirportAdapters.default(fetcher) { 10_000L }

        assertNotNull(adapters.getValue("CLT").fetch("CLT"))
        assertEquals("130", http.calls.last().headers["Api-Version"])
        assertNotNull(adapters.getValue("MCO").fetch("MCO"))
        assertEquals("140", http.calls.last().headers["Api-Version"])
        assertNotNull(adapters.getValue("HOU").fetch("HOU"))
        assertEquals("120", http.calls.last().headers["Api-Version"])
        assertNotNull(adapters.getValue("DEN").fetch("DEN"))
        assertEquals("https://www.flydenver.com/security/", http.calls.last().headers["Referer"])
        assertNotNull(adapters.getValue("DUS").fetch("DUS"))
        assertEquals("XMLHttpRequest", http.calls.last().headers["X-Requested-With"])
        assertNotNull(adapters.getValue("BLR").fetch("BLR"))
        assertEquals("https://www.bengaluruairport.com", http.calls.last().headers["Origin"])
        assertNotNull(adapters.getValue("BOG").fetch("BOG"))
        assertNull(adapters.getValue("SYD").fetch("SYD"))

        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            for (bad in listOf("", "not json", "<html>404</html>", "[]", "{}")) {
                assertTrue(MwaaParser.parse(bad).isEmpty())
                assertTrue(PhlParser.parse(bad).isEmpty())
                assertTrue(GspParser.parse(bad).isEmpty())
                assertTrue(DenParser.parse(bad).isEmpty())
                assertTrue(DusParser.parse(bad).isEmpty())
                assertTrue(BerParser.parse(bad).isEmpty())
                assertTrue(MucParser.parse(bad).isEmpty())
                assertTrue(SwedaviaParser.parse(bad).isEmpty())
                assertTrue(AvinorParser.parse(bad).isEmpty())
                assertTrue(CphParser.parse(bad).isEmpty())
                assertTrue(HelParser.parse(bad).isEmpty())
                assertTrue(LuxParser.parse(bad).isEmpty())
                assertTrue(HydParser.parse(bad).isEmpty())
                assertTrue(BlrParser.parse(bad).isEmpty())
                assertTrue(HndVacanParser.parse(bad).isEmpty())
                assertTrue(SydParser.parse(bad).isEmpty())
                assertTrue(BogParser.parse(bad).isEmpty())
                assertTrue(BnaParser.parse(bad).isEmpty())
                assertTrue(BwiParser.parse(bad).isEmpty())
                assertTrue(MspParser.parse(bad).isEmpty())
                assertTrue(MhtParser.parse(bad).isEmpty())
                assertTrue(CmhParser.parse(bad).isEmpty())
                assertTrue(CgnParser.parse(bad).isEmpty())
                assertTrue(BudParser.parse(bad).isEmpty())
                assertTrue(FcoParser.parse(bad).isEmpty())
            }
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Test fun `all 36 new airports resolve by name and coordinates`() {
        val cases = listOf(
            Triple("CLT", "Charlotte Douglas International Airport", 35.2140 to -80.9431),
            Triple("MCO", "Orlando International Airport", 28.4312 to -81.3081),
            Triple("IAH", "George Bush Intercontinental Airport", 29.9902 to -95.3368),
            Triple("HOU", "William P. Hobby Airport", 29.6454 to -95.2789),
            Triple("DCA", "Ronald Reagan Washington National Airport", 38.8512 to -77.0402),
            Triple("IAD", "Washington Dulles International Airport", 38.9531 to -77.4565),
            Triple("DEN", "Denver International Airport", 39.8561 to -104.6737),
            Triple("PHL", "Philadelphia International Airport", 39.8729 to -75.2437),
            Triple("CHS", "Charleston International Airport", 32.8986 to -80.0405),
            Triple("GSP", "Greenville-Spartanburg International Airport", 34.8957 to -82.2189),
            Triple("BNA", "Nashville International Airport", 36.1245 to -86.6782),
            Triple("BWI", "Baltimore/Washington International Thurgood Marshall Airport", 39.1754 to -76.6684),
            Triple("MSP", "Minneapolis-Saint Paul International Airport", 44.8848 to -93.2223),
            Triple("MHT", "Manchester-Boston Regional Airport", 42.9326 to -71.4357),
            Triple("CMH", "John Glenn Columbus International Airport", 39.9980 to -82.8919),
            Triple("BER", "Berlin Brandenburg Airport", 52.3667 to 13.5033),
            Triple("DUS", "D\u00FCsseldorf Airport", 51.2895 to 6.7668),
            Triple("MUC", "Munich Airport", 48.3537 to 11.7750),
            Triple("CGN", "Cologne Bonn Airport", 50.8659 to 7.1427),
            Triple("ARN", "Stockholm Arlanda Airport", 59.6519 to 17.9186),
            Triple("GOT", "G\u00F6teborg Landvetter Airport", 57.6628 to 12.2798),
            Triple("OSL", "Oslo Airport Gardermoen", 60.1976 to 11.1004),
            Triple("BGO", "Bergen Airport, Flesland", 60.2934 to 5.2181),
            Triple("SVG", "Stavanger Airport, Sola", 58.8767 to 5.6378),
            Triple("CPH", "K\u00F8benhavns Lufthavn", 55.6180 to 12.6508),
            Triple("HEL", "Helsinki-Vantaa Airport", 60.3172 to 24.9633),
            Triple("BUD", "Budapest Ferenc Liszt International Airport", 47.4369 to 19.2556),
            Triple("LUX", "Luxembourg Airport", 49.6233 to 6.2044),
            Triple("FCO", "Leonardo da Vinci Rome Fiumicino Airport", 41.8003 to 12.2389),
            Triple("HYD", "Rajiv Gandhi International Airport", 17.2403 to 78.4294),
            Triple("BLR", "Kempegowda International Airport Bengaluru", 13.1986 to 77.7066),
            Triple("TAE", "Daegu International Airport", 35.8941 to 128.6589),
            Triple("CJJ", "Cheongju International Airport", 36.7166 to 127.4991),
            Triple("HND", "Tokyo Haneda Airport", 35.5494 to 139.7798),
            Triple("SYD", "Sydney Kingsford Smith Airport", -33.9399 to 151.1753),
            Triple("BOG", "Aeropuerto Internacional El Dorado", 4.7016 to -74.1469),
        )
        for ((code, name, pos) in cases) {
            assertEquals(code, AirportIdentity.iataFor(name, "Airport", pos.first, pos.second))
            assertEquals(code, AirportIdentity.registered(code.lowercase(Locale.ROOT)))
        }
        assertEquals("Avinor", AirportIdentity.sourceLabel("avinor.no"))
        assertEquals("El Dorado Airport", AirportIdentity.sourceLabel("eldorado.aero"))
        assertNotNull(AirportIdentity.sourcePage("SYD", "sydneyairport.com.au"))
    }
}
