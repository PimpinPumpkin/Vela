package app.vela.core.data

import app.vela.core.config.Calibration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The community services' dials (SPEC 11, Community services): compiled defaults, pushed values,
 *  and the clamps that keep a bad push from flooding a service or stopping a feature. */
class OpenServiceDialsTest {
    private fun with(vararg kv: Pair<String, Double>) = Calibration.DEFAULT.copy(tuning = mapOf(*kv))
    private val d = OpenServiceDials

    @After fun restore() { RouterTestHooks.openRouterDown = false }

    @Test fun withNoDialTheCompiledDefaultsHold() {
        val c = Calibration.DEFAULT
        assertFalse(d.overpassOff(c))
        assertEquals(60_000L, d.overpassCooldownMs(c))
        assertEquals(OverpassEndpoints.ENDPOINTS, d.overpassMirrors(c))
        assertFalse(d.openRouterOff(c))
        assertEquals(3, d.osrmTries(c))
        assertEquals(2, d.valhallaTries(c))
        assertEquals("https://routing.openstreetmap.de", d.osrmBase(c))
        assertEquals("https://valhalla1.openstreetmap.de", d.valhallaBase(c))
        assertFalse(d.transitousOff(c))
        assertEquals("https://api.transitous.org", d.transitousBase(c))
        assertEquals(24, d.transitLineCells(c))
        assertEquals(3, d.transitLineConcurrency(c))
        assertEquals(15.0, d.transitStopsMinZoom(c), 0.0)
        assertEquals(60_000L, d.bikeShareRefreshMs(c))
        assertEquals(600_000L, d.bikeShareGroupsMs(c))
        assertFalse(d.nominatimOff(c))
        assertEquals(0L, d.nominatimGapMs(c))
    }

    @Test fun aPushedDialChangesTheLimit() {
        val c = with(
            "overpassCooldownSec" to 300.0, "osrmTries" to 1.0, "valhallaTries" to 3.0,
            "transitLineCells" to 12.0, "transitLineConcurrency" to 2.0, "transitStopsMinZoom" to 16.0,
            "bikeShareRefreshSec" to 120.0, "bikeShareGroupsMin" to 30.0, "nominatimGapMs" to 2500.0,
        )
        assertEquals(300_000L, d.overpassCooldownMs(c))
        assertEquals(1, d.osrmTries(c))
        assertEquals(3, d.valhallaTries(c))
        assertEquals(12, d.transitLineCells(c))
        assertEquals(2, d.transitLineConcurrency(c))
        assertEquals(16.0, d.transitStopsMinZoom(c), 0.0)
        assertEquals(120_000L, d.bikeShareRefreshMs(c))
        assertEquals(1_800_000L, d.bikeShareGroupsMs(c))
        assertEquals(2_500L, d.nominatimGapMs(c))
        // 0 turns the Overpass cooldown off.
        assertEquals(0L, d.overpassCooldownMs(with("overpassCooldownSec" to 0.0)))
    }

    @Test fun aBadPushIsClamped() {
        val low = with(
            "overpassCooldownSec" to -5.0, "osrmTries" to 0.0, "valhallaTries" to -1.0,
            "transitLineCells" to 0.0, "transitLineConcurrency" to 0.0, "transitStopsMinZoom" to 3.0,
            "bikeShareRefreshSec" to 1.0, "bikeShareGroupsMin" to 0.0, "nominatimGapMs" to 0.0,
        )
        assertEquals(0L, d.overpassCooldownMs(low))
        assertEquals(1, d.osrmTries(low))
        assertEquals(1, d.valhallaTries(low))
        assertEquals(4, d.transitLineCells(low))
        assertEquals(1, d.transitLineConcurrency(low))
        assertEquals(15.0, d.transitStopsMinZoom(low), 0.0)
        assertEquals(30_000L, d.bikeShareRefreshMs(low))
        assertEquals(300_000L, d.bikeShareGroupsMs(low))
        // Nominatim's gap is off at 0; any gap pushed is at least a second, their policy.
        assertEquals(0L, d.nominatimGapMs(low))
        assertEquals(1_000L, d.nominatimGapMs(with("nominatimGapMs" to 400.0)))
        assertEquals(0L, d.nominatimGapMs(with("nominatimGapMs" to -5.0)))
        val high = with(
            "overpassCooldownSec" to 1e9, "osrmTries" to 99.0, "valhallaTries" to 99.0,
            "transitLineCells" to 1e6, "transitLineConcurrency" to 64.0, "transitStopsMinZoom" to 22.0,
            "bikeShareRefreshSec" to 1e9, "bikeShareGroupsMin" to 1e9, "nominatimGapMs" to 1e9,
        )
        assertEquals(3_600_000L, d.overpassCooldownMs(high))
        assertEquals(3, d.osrmTries(high))
        assertEquals(3, d.valhallaTries(high))
        assertEquals(48, d.transitLineCells(high))
        assertEquals(6, d.transitLineConcurrency(high))
        assertEquals(18.0, d.transitStopsMinZoom(high), 0.0)
        assertEquals(600_000L, d.bikeShareRefreshMs(high))
        assertEquals(7_200_000L, d.bikeShareGroupsMs(high))
        assertEquals(10_000L, d.nominatimGapMs(high))
    }

    @Test fun aDialThatIsNotANumberIsTheDefault() {
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val c = with(
                "overpassCooldownSec" to bad, "osrmTries" to bad, "valhallaTries" to bad,
                "transitLineCells" to bad, "transitLineConcurrency" to bad, "transitStopsMinZoom" to bad,
                "bikeShareRefreshSec" to bad, "bikeShareGroupsMin" to bad, "nominatimGapMs" to bad,
                "overpassOff" to bad, "openRouterOff" to bad, "transitousOff" to bad, "nominatimOff" to bad,
            )
            assertEquals(60_000L, d.overpassCooldownMs(c))
            assertEquals(3, d.osrmTries(c))
            assertEquals(2, d.valhallaTries(c))
            assertEquals(24, d.transitLineCells(c))
            assertEquals(3, d.transitLineConcurrency(c))
            assertEquals(15.0, d.transitStopsMinZoom(c), 0.0)
            assertEquals(60_000L, d.bikeShareRefreshMs(c))
            assertEquals(600_000L, d.bikeShareGroupsMs(c))
            assertEquals(0L, d.nominatimGapMs(c))
            assertFalse(d.overpassOff(c) || d.openRouterOff(c) || d.transitousOff(c) || d.nominatimOff(c))
        }
    }

    @Test fun theOffSwitchesTurnOnFromAHalf() {
        for (key in listOf("overpassOff", "openRouterOff", "transitousOff", "nominatimOff")) {
            fun on(v: Double) = with(key to v).let {
                when (key) {
                    "overpassOff" -> d.overpassOff(it)
                    "openRouterOff" -> d.openRouterOff(it)
                    "transitousOff" -> d.transitousOff(it)
                    else -> d.nominatimOff(it)
                }
            }
            assertTrue(key, on(1.0))
            assertTrue(key, on(0.5))
            assertFalse(key, on(0.4))
            assertFalse(key, on(0.0))
            assertFalse(key, on(-1.0))
        }
    }

    @Test fun theAdbOpenRouterHookStillWorks() {
        RouterTestHooks.openRouterDown = true
        assertTrue(d.openRouterOff(Calibration.DEFAULT))
        RouterTestHooks.openRouterDown = false
        assertFalse(d.openRouterOff(Calibration.DEFAULT))
    }

    @Test fun theAppsCompiledConstantsAreTheDialDefaults() {
        assertEquals(d.TRANSIT_LINE_CELLS, d.transitLineCells(Calibration.DEFAULT))
        assertEquals(d.TRANSIT_LINE_CONCURRENCY, d.transitLineConcurrency(Calibration.DEFAULT))
        assertEquals(d.TRANSIT_STOPS_MIN_ZOOM, d.transitStopsMinZoom(Calibration.DEFAULT), 0.0)
        assertEquals(d.BIKE_SHARE_REFRESH_MS, d.bikeShareRefreshMs(Calibration.DEFAULT))
        assertEquals(d.BIKE_SHARE_GROUPS_MS, d.bikeShareGroupsMs(Calibration.DEFAULT))
        assertEquals(d.NOMINATIM_GAP_MS, d.nominatimGapMs(Calibration.DEFAULT))
    }

    @Test fun anOpenDataAddressMovesByItsLongestStartOrStops() {
        val c = Calibration.DEFAULT.copy(openDataUrls = mapOf(
            "https://a.example.org" to "https://b.example.org/m",
            "https://a.example.org/v1" to "https://c.example.org",
            "https://gone.example.org" to "",
        ))
        assertEquals("https://b.example.org/m/x?q=1", d.openDataUrl("https://a.example.org/x?q=1", c))
        assertEquals("https://c.example.org/x", d.openDataUrl("https://a.example.org/v1/x", c))
        assertEquals("https://b.example.org/m/v10", d.openDataUrl("https://a.example.org/v10", c))
        assertEquals("https://a.example.organic/x", d.openDataUrl("https://a.example.organic/x", c))
        assertEquals(null, d.openDataUrl("https://gone.example.org/x", c))
        assertEquals("https://a.example.org/x", d.openDataUrl("https://a.example.org/x", Calibration.DEFAULT))
    }
}
