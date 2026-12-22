package app.vela.core.hazard

import app.vela.core.config.CalibrationStore
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the weather services are asked for, and that a failure is never an empty list. */
class HazardFetchTest {
    private val asked = ArrayList<String>()

    /** Answers each request by its address; null is an HTTP 500. */
    private fun client(answer: (String) -> String?): OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val url = chain.request().url.toString()
        asked += url
        val text = answer(url)
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (text == null) 500 else 200).message("x")
            .body((text ?: "").toResponseBody("application/json".toMediaType())).build()
    }).build()

    private val toronto = HazardPolicy.Box(43.5, -79.6, 43.9, -79.1)
    private val davis = HazardPolicy.Box(38.4, -121.9, 38.6, -121.6)

    private fun canada(type: String) = """{"features":[{"id":"$type","properties":{"alert_type":"$type","alert_name_en":"rainfall $type"},
        "geometry":{"type":"Polygon","coordinates":[[[-80.0,43.0],[-79.0,43.0],[-79.0,44.0],[-80.0,43.0]]]}}]}"""

    private fun canadaIds(http: OkHttpClient) = HazardFetch.eccc(http, toronto, french = false)?.map { it.id }

    @Test fun aFailedWarningsRequestIsAFailureEvenWhenWatchesAnswer() {
        assertNull(canadaIds(client { if ("alert_type=watch" in it) canada("watch") else null }))
        assertEquals(listOf("warning"), canadaIds(client { if ("alert_type=warning" in it) canada("warning") else null }))
        assertEquals(listOf("warning", "watch"), canadaIds(client { if ("alert_type=watch" in it) canada("watch") else canada("warning") }))
    }

    @Test fun eachServiceIsAskedForItsOwnAreaOnly() {
        val none = client { """{"features":[]}""" }
        assertTrue(HazardFetch.eccc(none, davis, french = false)!!.isEmpty())
        assertTrue(asked.isEmpty())
        HazardFetch.nws(none, davis)
        assertTrue(asked.single(), asked.single().endsWith("&area=CA,PZ"))
        asked.clear()
        HazardFetch.eccc(none, toronto, french = true)
        assertTrue(asked.all { "bbox=-79.60,43.50,-79.10,43.90" in it && "lang=fr" in it })
    }

    @Test fun zonesOfOneRequestAreJoinedByTheirCode() {
        val row = { x: Double -> """{"properties":{"state_zone":"CA017"},"geometry":{"type":"Polygon","coordinates":[[[$x,38.0],[${x + 0.1},38.0],[$x,38.1],[$x,38.0]]]}}""" }
        val got = HazardFetch.zones(client { """{"features":[${row(-121.9)},${row(-121.5)}]}""" }, listOf("https://api.weather.gov/zones/forecast/CAZ017"))!!
        assertEquals(setOf("forecast/CAZ017"), got.keys)
        assertEquals(2, got.getValue("forecast/CAZ017").size)
        assertNull(HazardFetch.zones(client { null }, listOf("CAZ017")))
    }

    @Test fun aReplyPastTheLimitIsAFailure() {
        assertNull(HazardFetch.read(client { "x".repeat(5_000) }, "https://api.weather.gov/x", 1_000) { it.readBytes().size })
        assertEquals(5_000, HazardFetch.read(client { "x".repeat(5_000) }, "https://api.weather.gov/x", 5_000) { it.readBytes().size })
    }

    @Test fun theRemoteSettingsMoveAServerOrSwitchItOff() {
        val c = CalibrationStore.parseBundle("""{"version": 99, "weatherWarningServers": {"nws": "https://nws.example.org/", "eccc": "", "nwsZones": "http://plain.example.org"}}""")!!
        assertEquals(mapOf("nws" to "https://nws.example.org", "eccc" to ""), c.weatherWarningServers)
        assertEquals("https://nws.example.org", HazardFetch.server(HazardFetch.NWS, c.weatherWarningServers))
        assertNull(HazardFetch.server(HazardFetch.ECCC, c.weatherWarningServers))
        assertEquals(HazardFetch.SERVERS[HazardFetch.NWS_ZONES], HazardFetch.server(HazardFetch.NWS_ZONES, c.weatherWarningServers))
    }
}
