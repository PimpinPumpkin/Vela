package app.vela.core.config

import app.vela.core.data.OverpassEndpoints
import org.junit.Assert.assertEquals
import org.junit.Test

/** The community services' addresses in the remote settings (SPEC 11, Community services):
 *  https only, a bad entry dropped, and the compiled address when nothing usable is left. */
class OpenServiceCalibrationTest {
    private fun parse(fields: String) = CalibrationStore.parseBundle("""{"version": 99, $fields}""")!!

    @Test fun withNoFieldTheCompiledAddressesHold() {
        val c = CalibrationStore.parseBundle("""{"version": 99}""")!!
        assertEquals(OverpassEndpoints.ENDPOINTS, c.overpassMirrors)
        assertEquals("https://routing.openstreetmap.de", c.osrmBaseUrl)
        assertEquals("https://valhalla1.openstreetmap.de", c.valhallaBaseUrl)
        assertEquals("https://api.transitous.org", c.transitousBaseUrl)
        assertEquals(c.overpassMirrors, Calibration.DEFAULT.overpassMirrors)
    }

    @Test fun goodAddressesAreAdoptedWithoutATrailingSlash() {
        val c = parse(
            """"osrmBaseUrl": "https://osrm.example.org/", "valhallaBaseUrl": " https://valhalla.example.org/v1 ",
               "transitousBaseUrl": "https://motis.example.org"""",
        )
        assertEquals("https://osrm.example.org", c.osrmBaseUrl)
        assertEquals("https://valhalla.example.org/v1", c.valhallaBaseUrl)
        assertEquals("https://motis.example.org", c.transitousBaseUrl)
    }

    @Test fun aBadAddressKeepsTheCompiledOne() {
        for (bad in listOf(
            "\"http://osrm.example.org\"", "\"ftp://osrm.example.org\"", "\"https://\"", "\"https:///path\"",
            "\"https://osrm.example.org/a b\"", "\"https://osrm.example.org/?x=1\"", "\"https://osrm.example.org/#top\"",
            "\"\"", "\"   \"", "42", "[\"https://osrm.example.org\"]", "{}", "null",
            "\"https://osrm.example.org/" + "a".repeat(300) + "\"",
        )) {
            val c = parse(""""osrmBaseUrl": $bad, "valhallaBaseUrl": $bad, "transitousBaseUrl": $bad""")
            assertEquals(bad, "https://routing.openstreetmap.de", c.osrmBaseUrl)
            assertEquals(bad, "https://valhalla1.openstreetmap.de", c.valhallaBaseUrl)
            assertEquals(bad, "https://api.transitous.org", c.transitousBaseUrl)
        }
        // One bad address does not reject the bundle or the other fields.
        val c = parse(""""osrmBaseUrl": "http://plain.example.org", "transitousBaseUrl": "https://motis.example.org"""")
        assertEquals(99, c.version)
        assertEquals("https://routing.openstreetmap.de", c.osrmBaseUrl)
        assertEquals("https://motis.example.org", c.transitousBaseUrl)
    }

    @Test fun openDataAddressesMoveOrStopAndABadEntryIsDroppedAlone() {
        val c = parse(
            """"openDataUrls": {"https://old.example.org/api/": "https://new.example.org/v2/",
                "https://gone.example.org": "", "http://plain.example.org": "https://x.example.org",
                "https://bad.example.org": "http://plain.example.org", "https://n.example.org": 7}""",
        )
        assertEquals(mapOf("https://old.example.org/api" to "https://new.example.org/v2", "https://gone.example.org" to ""), c.openDataUrls)
        assertEquals(emptyMap<String, String>(), parse(""""openDataUrls": ["https://a.example.org"]""").openDataUrls)
        assertEquals(emptyMap<String, String>(), Calibration.DEFAULT.openDataUrls)
    }

    @Test fun overpassMirrorsKeepTheGoodOnesInOrderAtMostEight() {
        val c = parse(
            """"overpassMirrors": [
                "https://b.example.org/api/interpreter", "http://plain.example.org/api/interpreter",
                "https://a.example.org/api/interpreter/", 7, "https://b.example.org/api/interpreter",
                "https://q.example.org/api/interpreter?data=", "not a url"
            ]""",
        )
        assertEquals(listOf("https://b.example.org/api/interpreter", "https://a.example.org/api/interpreter"), c.overpassMirrors)
        val many = (1..12).joinToString(",", "[", "]") { "\"https://m$it.example.org/api/interpreter\"" }
        assertEquals((1..8).map { "https://m$it.example.org/api/interpreter" }, parse(""""overpassMirrors": $many""").overpassMirrors)
    }

    @Test fun overpassMirrorsWithNothingUsableKeepTheCompiledList() {
        for (bad in listOf("[]", "[\"http://plain.example.org\"]", "\"https://one.example.org/api/interpreter\"", "{}", "null")) {
            assertEquals(bad, OverpassEndpoints.ENDPOINTS, parse(""""overpassMirrors": $bad""").overpassMirrors)
        }
    }
}
