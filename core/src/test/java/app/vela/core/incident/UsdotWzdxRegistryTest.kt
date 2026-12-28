package app.vela.core.incident

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dynamic USDOT WZDx Feed Registry parsing and runtime resolution in [IncidentFetch]. */
class UsdotWzdxRegistryTest {
    private val omaha = IncidentBox(41.20, -96.05, 41.32, -95.90)

    private val registryReply = """
        [
          {"state":"nebraska","feedname":"omaha","active":true,"needapikey":false,"url":{"url":"https://feed.example.org/omaha.json"}},
          {"state":"colorado","feedname":"cdot","active":true,"needapikey":true,"url":{"url":"https://feed.example.org/cdot.json"}},
          {"state":"test","feedname":"old","active":false,"needapikey":false,"url":{"url":"https://feed.example.org/old.json"}},
          {"state":"test","feedname":"plain","active":true,"needapikey":false,"url":{"url":"http://feed.example.org/plain.json"}}
        ]
    """.trimIndent()

    private val omahaZone = """
        {"type":"FeatureCollection","features":[
          {"id":"z1","type":"Feature","geometry":{"type":"LineString","coordinates":[[-95.95,41.26],[-95.94,41.26]]},
           "properties":{"core_details":{"event_type":"work-zone","road_names":["Dodge St"],"description":"Right lane closed"},
           "vehicle_impact":"some-lanes-closed","start_date":"2026-01-01T00:00:00Z","end_date":"2030-01-01T00:00:00Z"}},
          {"id":"permit","type":"Feature","geometry":{"type":"LineString","coordinates":[[-95.97,41.27],[-95.96,41.27]]},
           "properties":{"core_details":{"event_type":"work-zone","description":"Street cut: No"},
           "vehicle_impact":"unknown","start_date":"2026-01-01T00:00:00Z","end_date":"2030-01-01T00:00:00Z"}}
        ]}
    """.trimIndent()

    @Test fun parseKeepsOnlyActiveKeylessHttpsEntries() {
        val map = UsdotWzdxRegistry.parse(registryReply)
        assertEquals(mapOf("omaha" to "https://feed.example.org/omaha.json"), map)
        assertEquals(emptyMap<String, String>(), UsdotWzdxRegistry.parse("not json"))
    }

    @Test fun registryFeedResolvesAtRuntimeAndCachesLookupFor24Hours() = runBlocking {
        var clock = 1_780_000_000_000L
        val asked = ArrayList<String>()
        val fetch = IncidentFetch(
            OkHttpClient(),
            { clock },
            { mapOf("wzdx-ia" to emptyList()) },
        ) { url ->
            asked += url
            when (url) {
                UsdotWzdxRegistry.REGISTRY_URL -> registryReply
                "https://feed.example.org/omaha.json" -> omahaZone
                else -> null
            }
        }
        val first = fetch.inView(omaha)!!
        assertEquals(1, first.size)
        assertEquals("wzdx-omaha", first.single().source)
        assertEquals(listOf(UsdotWzdxRegistry.REGISTRY_URL, "https://feed.example.org/omaha.json"), asked)

        // Feed cache expires after 6 minutes; registry stays cached for 24 hours.
        clock += 6 * 60_000L
        fetch.inView(omaha)
        assertEquals(
            listOf(
                UsdotWzdxRegistry.REGISTRY_URL,
                "https://feed.example.org/omaha.json",
                "https://feed.example.org/omaha.json",
            ),
            asked,
        )

        // After 24 hours, registry refreshes.
        clock += UsdotWzdxRegistry.TTL_MS
        fetch.inView(omaha)
        assertEquals(2, asked.count { it == UsdotWzdxRegistry.REGISTRY_URL })
    }

    @Test fun aRegistryReplyWithNoRowIsNotAskedAgainAtOnce() = runBlocking {
        val asked = ArrayList<String>()
        val fetch = IncidentFetch(OkHttpClient(), { 1_780_000_000_000L }, { mapOf("wzdx-ia" to emptyList()) }) { url -> asked += url; "[]" }
        assertNull(fetch.inView(omaha))
        assertNull(fetch.inView(omaha))
        assertEquals(listOf(UsdotWzdxRegistry.REGISTRY_URL), asked)
    }

    @Test fun registryFailureReturnsNullAndRemoteOverrideSkipsRegistry() = runBlocking {
        var clock = 1_780_000_000_000L
        val asked = ArrayList<String>()
        val failing = IncidentFetch(
            OkHttpClient(),
            { clock },
            { mapOf("wzdx-ia" to emptyList()) },
        ) { url -> asked += url; null }
        assertNull(failing.inView(omaha))
        assertEquals(listOf(UsdotWzdxRegistry.REGISTRY_URL), asked)

        asked.clear()
        val moved = IncidentFetch(
            OkHttpClient(),
            { clock },
            { mapOf("wzdx-ia" to emptyList(), "wzdx-omaha" to listOf("https://override.example.org/omaha.json")) },
        ) { url ->
            asked += url
            omahaZone
        }
        assertEquals(1, moved.inView(omaha)!!.size)
        assertEquals(listOf("https://override.example.org/omaha.json"), asked)
        assertTrue(IncidentFeeds.all.any { it.id == "wzdx-ks" })
        assertTrue(IncidentFeeds.all.any { it.id == "wzdx-la" })
        assertTrue(IncidentFeeds.all.any { it.id == "wzdx-fl" })
    }
}
