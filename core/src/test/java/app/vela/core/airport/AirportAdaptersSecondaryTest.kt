package app.vela.core.airport

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class AirportAdaptersSecondaryTest {
    private val keys = listOf("DFW", "CVG", "PIT", "MIA", "CLT", "MCO", "IAH", "HOU", "DEN", "LAS", "CHS").associateWith { "test-key-0123456789" }
    init { AirportKeys.read = { keys } }

    private val fixedNowMs = 1_765_130_400_000L // 18:00 UTC

    @Test fun `Lufthaven reads Amsterdam Schiphol live checkpoints`() {
        val list = LufthavenParser.parse(airportFixture("luft_ams.json"), fixedNowMs)
        assertEquals(7, list.size)
        assertTrue(list.all { it.kind == CheckpointKind.SECURITY && it.status == CheckpointStatus.OPEN && it.note == null })
        assertEquals(13, list.first { it.name == "Departure Hall 1 Security (VF1)" }.maxMinutes)
        assertEquals(14, AirportWait("AMS", list, "lufthaven.app", fixedNowMs).worstSecurityMinutes)
        assertFalse(AirportWait("AMS", list, "lufthaven.app", fixedNowMs).isEstimate)
    }

    @Test fun `Lufthaven labels Boston PreCheck lanes distinctly from standard lanes`() {
        val list = LufthavenParser.parse(airportFixture("luft_bos.json"), fixedNowMs)
        assertEquals(11, list.size)
        val std = list.first { it.name == "Checkpoint 1: A Gates" }
        val pre = list.first { it.name == "Checkpoint 1: A Gates PreCheck" }
        assertEquals(CheckpointKind.SECURITY, std.kind)
        assertEquals(26, std.maxMinutes)
        assertEquals(CheckpointKind.SECURITY_PRECHECK, pre.kind)
        assertEquals(23, pre.maxMinutes)
    }

    @Test fun `Lufthaven classifies Paris CDG and Doha immigration as passport control`() {
        val cdg = LufthavenParser.parse(airportFixture("luft_cdg.json"), fixedNowMs)
        assertTrue(cdg.any { it.kind == CheckpointKind.SECURITY && it.name == "Terminal 1 Security" })
        assertTrue(cdg.any { it.kind == CheckpointKind.PASSPORT && it.name.contains("Immigration") })

        val doh = LufthavenParser.parse(airportFixture("luft_doh.json"), fixedNowMs)
        assertEquals(3, doh.size)
        assertEquals(1, doh.count { it.kind == CheckpointKind.SECURITY })
        assertEquals(2, doh.count { it.kind == CheckpointKind.PASSPORT })
        val w = AirportWait("DOH", doh, "lufthaven.app", fixedNowMs)
        assertEquals(1, w.worstSecurityMinutes)
        assertFalse(w.isEstimate)
    }

    @Test fun `Lufthaven drops Manchester staff-only lanes`() {
        val man = LufthavenParser.parse(airportFixture("luft_man.json"), fixedNowMs)
        assertEquals(3, man.size)
        assertTrue(man.none { it.name.contains("Staff", ignoreCase = true) })
        assertEquals(8, AirportWait("MAN", man, "lufthaven.app", fixedNowMs).worstSecurityMinutes)
    }

    @Test fun `Lufthaven falls back to historical UTC estimate when current is null or stale`() {
        val hist = LufthavenParser.parse(airportFixture("luft_lax_hist.json"), fixedNowMs)
        assertEquals(1, hist.size)
        assertEquals("Security", hist[0].name)
        assertEquals(11, hist[0].maxMinutes) // hour_utc 18 has p50 = 11.1
        assertEquals("Estimate", hist[0].note)
        assertTrue(AirportWait("LAX", hist, "lufthaven.app", fixedNowMs).isEstimate)

        val staleJson = """{"airport":"EMA","current":{"wait_minutes":1,"age_minutes":240},"checkpoints":[{"name":"TT1 CS","wait":1,"precheck":false}],"historical":[{"hour_utc":18,"avg":9.0,"p50":8.4,"sample_count":100}]}"""
        val stale = LufthavenParser.parse(staleJson, fixedNowMs)
        assertEquals(1, stale.size)
        assertEquals(8, stale[0].maxMinutes)
        assertEquals("Estimate", stale[0].note)
    }

    @Test fun `FlightQueue prefers unquantized rawRealTimeData for live multi-terminal Delhi and Auckland`() {
        val del = FlightQueueParser.parse(airportFixture("fq_del_live.html"))
        val delSec = del.filter { it.kind == CheckpointKind.SECURITY }
        val delPass = del.filter { it.kind == CheckpointKind.PASSPORT }
        assertEquals(4, delSec.size)
        assertEquals(3, delSec.first { it.name == "Terminal 1 Domestic Security" }.maxMinutes)
        assertEquals(6, delSec.first { it.name == "Terminal 2 Domestic Security" }.maxMinutes)
        assertEquals(5, delSec.first { it.name == "Terminal 3 Domestic Security" }.maxMinutes)
        assertEquals(3, delSec.first { it.name == "Terminal 3 International Security" }.maxMinutes)
        assertTrue(delSec.all { it.note == null })
        assertEquals(1, delPass.size)
        assertEquals(7 to 22, delPass[0].minMinutes to delPass[0].maxMinutes)
        assertEquals("Estimate", delPass[0].note)
        assertFalse(AirportWait("DEL", del, "flightqueue.com", fixedNowMs).isEstimate)

        val akl = FlightQueueParser.parse(airportFixture("fq_akl_live.html"))
        val aklSec = akl.filter { it.kind == CheckpointKind.SECURITY }
        assertEquals(listOf("Security", "International Security", "Transfer Security"), aklSec.map { it.name })
        assertEquals(listOf(6, 5, 5), aklSec.map { it.maxMinutes })
        assertFalse(AirportWait("AKL", akl, "flightqueue.com", fixedNowMs).isEstimate)
    }

    @Test fun `FlightQueue reads live Gatwick security and per-terminal passport estimates`() {
        val lgw = FlightQueueParser.parse(airportFixture("fq_lgw_live.html"))
        val sec = lgw.filter { it.kind == CheckpointKind.SECURITY }
        val pass = lgw.filter { it.kind == CheckpointKind.PASSPORT }
        assertEquals(1, sec.size)
        assertEquals("Security", sec[0].name)
        assertEquals(15, sec[0].maxMinutes)
        assertNull(sec[0].note)
        assertEquals(listOf("North Passport control", "South Passport control"), pass.map { it.name })
        assertTrue(pass.all { it.note == "Estimate" && it.maxMinutes == 7 })
        val w = AirportWait("LGW", lgw, "flightqueue.com", fixedNowMs)
        assertFalse(w.isEstimate)
        assertEquals(WaitSeverity.AMBER, w.severity)
    }

    @Test fun `FlightQueue reads modeled Dubai and Johannesburg estimates from forecastRows NOW`() {
        val dxb = FlightQueueParser.parse(airportFixture("fq_dxb_est.html"))
        assertEquals(2, dxb.size)
        val dxbSec = dxb.first { it.kind == CheckpointKind.SECURITY }
        assertEquals(9, dxbSec.maxMinutes)
        assertEquals("Estimate", dxbSec.note)
        assertTrue(AirportWait("DXB", dxb, "flightqueue.com", fixedNowMs).isEstimate)

        val jnb = FlightQueueParser.parse(airportFixture("fq_jnb_est.html"))
        assertEquals(2, jnb.size)
        val jnbSec = jnb.first { it.kind == CheckpointKind.SECURITY }
        val jnbPass = jnb.first { it.kind == CheckpointKind.PASSPORT }
        assertEquals(4, jnbSec.maxMinutes)
        assertEquals("Estimate", jnbSec.note)
        assertEquals(22 to 37, jnbPass.minMinutes to jnbPass.maxMinutes)
        assertEquals("Estimate", jnbPass.note)
        val w = AirportWait("JNB", jnb, "flightqueue.com", fixedNowMs)
        assertTrue(w.isEstimate)
        assertEquals(4, w.worstSecurityMinutes)
        assertEquals(WaitSeverity.GREEN, w.severity)
    }

    @Test fun `FlightQueue handles escaped RSC payloads and rejects decoys or garbage`() {
        val escaped = """<script>self.__next_f.push([1,"{\"waitTimes\":{\"security\":{\"value\":12,\"source\":\"estimated\",\"provenance\":\"model\"}}}"])</script>"""
        val parsed = FlightQueueParser.parse(escaped)
        assertEquals(1, parsed.size)
        assertEquals(12, parsed[0].maxMinutes)
        assertEquals("Estimate", parsed[0].note)

        val decoyOnly = """<script>{"waitTimes":{"title":"Current Wait Times","security":"Security Wait Times"}}</script>"""
        assertTrue(FlightQueueParser.parse(decoyOnly).isEmpty())
        assertTrue(FlightQueueParser.parse("<html>down</html>").isEmpty())
        assertTrue(LufthavenParser.parse("<html>down</html>", fixedNowMs).isEmpty())
    }

    @Test fun `secondary parsers survive Turkish default locale`() {
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            assertTrue(LufthavenParser.parse(airportFixture("luft_cdg.json"), fixedNowMs).any { it.kind == CheckpointKind.PASSPORT })
            assertEquals(4, FlightQueueParser.parse(airportFixture("fq_del_live.html")).count { it.kind == CheckpointKind.SECURITY })
            assertEquals(9, FlightQueueParser.parse(airportFixture("fq_dxb_est.html")).first().maxMinutes)
        } finally {
            Locale.setDefault(prev)
        }
    }

    @Test fun `official direct feeds always keep precedence over secondary adapters`() = runBlocking {
        val seenUrls = ArrayList<String>()
        val http = AirportHttp { url ->
            seenUrls += url
            when {
                "lufthaven-api" in url -> AirportHttpReply(200, airportFixture("luft_ams.json"))
                "flightqueue.com" in url -> AirportHttpReply(200, airportFixture("fq_jnb_est.html"))
                "dublinairport" in url -> AirportHttpReply(200, airportFixture("dub.json"))
                else -> null
            }
        }
        val fetcher = AirportFetcher(http, { fixedNowMs }, timeoutMs = 500)
        val reg = AirportAdapters.default(fetcher, { fixedNowMs })
        assertEquals(407, reg.size)
        assertEquals("api.dublinairport.com", reg["DUB"]?.source)
        assertEquals("api-dp-prod.dp.heathrow.com", reg["LHR"]?.source)
        assertEquals("sydneyairport.com.au", reg["SYD"]?.source)
        assertEquals("eldorado.aero", reg["BOG"]?.source)
        assertEquals("lufthaven.app", reg["AMS"]?.source)
        assertEquals("lufthaven.app", reg["DOH"]?.source)
        assertEquals("flightqueue.com", reg["JNB"]?.source)
        assertEquals("flightqueue.com", reg["DXB"]?.source)
        assertNull(reg["PHX"])

        val repo = AirportWaitRepository(reg, { fixedNowMs })
        val ams = repo.forAirport("AMS")
        assertNotNull(ams)
        assertEquals("lufthaven.app", ams!!.source)
        assertFalse(ams.isEstimate)

        val jnb = repo.forAirport("JNB")
        assertNotNull(jnb)
        assertEquals("flightqueue.com", jnb!!.source)
        assertTrue(jnb.isEstimate)
        assertTrue(seenUrls.any { it.endsWith("?airport=AMS") })
        assertTrue(seenUrls.any { it.endsWith("/airport/JNB") })
    }

    @Test fun `secondary airports resolve across all six inhabited continents with source labels and pages`() {
        // Africa
        assertEquals("JNB", AirportIdentity.iataFor("O.R. Tambo International Airport", "Airport", -26.1367, 28.2411))
        assertEquals("CAI", AirportIdentity.iataFor("Cairo International Airport", "Airport", 30.1115, 31.3967))
        assertEquals("CMN", AirportIdentity.iataFor("Mohammed V International Airport", "Airport", 33.3675, -7.5900))
        assertEquals("NBO", AirportIdentity.iataFor("Jomo Kenyatta International Airport", "Airport", -1.3192, 36.9278))
        // Middle East
        assertEquals("DOH", AirportIdentity.iataFor("Hamad International Airport", "Airport", 25.2731, 51.6081))
        assertEquals("DXB", AirportIdentity.iataFor("Dubai International Airport", "Airport", 25.2528, 55.3644))
        assertEquals("TLV", AirportIdentity.iataFor("Ben Gurion Airport", "Airport", 32.0114, 34.8867))
        // Europe
        assertEquals("AMS", AirportIdentity.iataFor("Amsterdam Airport Schiphol", "Airport", 52.3086, 4.7639))
        assertEquals("CDG", AirportIdentity.iataFor("Paris Charles de Gaulle Airport", "Airport", 49.0090, 2.5541))
        assertEquals("ZRH", AirportIdentity.iataFor("Zurich Airport", "Airport", 47.4647, 8.5492))
        assertEquals("LGW", AirportIdentity.iataFor("London Gatwick Airport", "Airport", 51.1481, -0.1903))
        // Asia
        assertEquals("SIN", AirportIdentity.iataFor("Singapore Changi Airport", "Airport", 1.3502, 103.9940))
        assertEquals("DEL", AirportIdentity.iataFor("Indira Gandhi International Airport", "Airport", 28.5665, 77.1031))
        assertEquals("HKG", AirportIdentity.iataFor("Hong Kong International Airport", "Airport", 22.3089, 113.9146))
        // Oceania
        assertEquals("MEL", AirportIdentity.iataFor("Melbourne Airport", "Airport", -37.6733, 144.8433))
        assertEquals("AKL", AirportIdentity.iataFor("Auckland Airport", "Airport", -37.0082, 174.7917))
        // North and South America
        assertEquals("BOS", AirportIdentity.iataFor("Boston Logan International Airport", "Airport", 42.3656, -71.0096))
        assertEquals("MEX", AirportIdentity.iataFor("Benito Juarez International Airport", "Airport", 19.4363, -99.0721))
        assertEquals("GRU", AirportIdentity.iataFor("Sao Paulo Guarulhos International Airport", "Airport", -23.4356, -46.4731))

        assertEquals("Lufthaven", AirportIdentity.sourceLabel("lufthaven.app"))
        assertEquals("FlightQueue", AirportIdentity.sourceLabel("flightqueue.com"))
        assertEquals("https://github.com/Lufthaven/lufthaven-mcp", AirportIdentity.sourcePage("AMS", "lufthaven.app"))
        assertEquals("https://flightqueue.com/airport/DXB", AirportIdentity.sourcePage("DXB", "flightqueue.com"))
    }
}
