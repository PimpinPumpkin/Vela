package app.vela.core.incident

import app.vela.core.config.CalibrationStore
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the map asks the incident feeds for, what it keeps, and what the remote settings can change. */
class IncidentFetchTest {
    private val kentucky = IncidentBox(37.9, -84.6, 38.1, -84.4) // one feed covers it: wzdx-ky
    private val url = IncidentFeeds.all.single { it.id == "wzdx-ky" }.urls.single()

    private fun zone(id: String, lat: Double, lng: Double) =
        """{"id":"$id","type":"Feature","geometry":{"type":"LineString","coordinates":[[$lng,$lat],[$lng,${lat + 0.002}]]},
           "properties":{"core_details":{"event_type":"work-zone","road_names":["US 13"],"description":"Left lane closed"},
           "vehicle_impact":"some-lanes-closed","start_date":"2026-01-01T00:00:00Z","end_date":"2030-01-01T00:00:00Z"}}"""

    private fun reply(vararg zones: String) = """{"type":"FeatureCollection","features":[${zones.joinToString(",")}]}"""

    private var googleOff = false
    private var clock = 1_780_000_000_000L
    private val asked = ArrayList<String>()

    private fun fetch(moved: Map<String, List<String>> = emptyMap(), body: (String) -> String?) =
        IncidentFetch(OkHttpClient(), { clock }, { moved }, { googleOff }) { u -> asked += u; body(u) }

    @Test fun aSecondViewInsideTheCacheTimeAsksNothing() = runBlocking {
        val f = fetch { reply(zone("a", 38.0, -84.5), zone("outside", 38.7, -84.5)) }
        assertEquals(1, f.inView(kentucky)!!.size)
        assertEquals(1, f.inView(kentucky)!!.size)
        assertEquals(listOf(url), asked)
        clock += 6 * 60_000L
        f.inView(kentucky)
        assertEquals(2, asked.size)
    }

    @Test fun aFailureIsNotAnEmptyMapAndIsAskedAgainLater() = runBlocking {
        var up = false
        val f = fetch { if (up) reply(zone("a", 38.0, -84.5)) else null }
        assertNull(f.inView(kentucky))
        up = true
        assertNull(f.inView(kentucky))
        assertEquals(1, asked.size)
        clock += IncidentFetch.RETRY_MS
        assertEquals(1, f.inView(kentucky)!!.size)
    }

    @Test fun aViewNoFeedCoversAsksNothing() = runBlocking {
        val f = fetch { error("no request expected") }
        assertEquals(emptyList<RoadIncident>(), f.inView(IncidentBox(0.0, -30.0, 0.5, -29.5)))
        assertTrue(asked.isEmpty())
    }

    @Test fun theRemoteSettingsMoveAFeedOrTurnItOff() = runBlocking {
        fetch(mapOf("wzdx-ky" to listOf("https://moved.example.org/feed"))) { reply() }.inView(kentucky)
        assertEquals(listOf("https://moved.example.org/feed"), asked)
        asked.clear()
        assertEquals(emptyList<RoadIncident>(), fetch(mapOf("wzdx-ky" to emptyList())) { reply() }.inView(kentucky))
        assertTrue(asked.isEmpty())
    }

    @Test fun aFeedOnAGoogleHostIsLeftOutWithGoogleOff() = runBlocking {
        assertTrue(IncidentFeeds.covering(kentucky).any { f -> f.urls.any(IncidentFetch::onGoogle) })
        googleOff = true
        fetch { reply() }.inView(kentucky)
        assertTrue(asked.toString(), asked.none(IncidentFetch::onGoogle))
        googleOff = false
        fetch { reply() }.inView(kentucky)
        assertTrue(asked.any(IncidentFetch::onGoogle))
    }

    @Test fun aBundleKeepsUsableAddressesAndDropsTheRest() {
        val c = CalibrationStore.parseBundle(
            """{"version": 99, "roadIncidentFeeds": {"a": ["https://a.example.org/x?y=1", "http://plain.example.org"], "off": [], "bad": ["ftp://x"], "511ga.org": ["Incidents"]}}""",
        )!!
        assertEquals(mapOf("a" to listOf("https://a.example.org/x?y=1"), "off" to emptyList(), "511ga.org" to listOf("Incidents")), c.roadIncidentFeeds)
        assertFalse("bad" in c.roadIncidentFeeds)
        assertTrue(CalibrationStore.parseBundle("""{"version": 99}""")!!.roadIncidentFeeds.isEmpty())
    }

    @Test fun aTooltipPageBecomesPlainLines() {
        val html = """<div><h4>Current Roadwork</h4><table><tr><td>Work on US 13 &amp; Main St.</td></tr><!--x--><tr><th>Start Time</th><td>8:00 AM</td></tr></table></div>"""
        assertEquals("Work on US 13 & Main St.\nStart Time: 8:00 AM", IncidentFetch.plainText(html))
    }

    @Test fun aPackedFileIsUnpackedUnderTheSameLimit() {
        val raw = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write("hello".repeat(1000).toByteArray()) } }.toByteArray()
        assertEquals(5000, IncidentFetch.unpack(raw)!!.length)
        assertNull(IncidentFetch.unpack(raw, max = 1000))
    }
}
