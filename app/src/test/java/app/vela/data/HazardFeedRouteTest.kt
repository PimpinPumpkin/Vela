package app.vela.data

import app.vela.core.hazard.Hazard
import app.vela.core.hazard.HazardCacheCodec
import app.vela.core.hazard.HazardKind
import app.vela.core.hazard.HazardSeverity
import app.vela.core.hazard.HazardSource
import app.vela.core.model.LatLng
import app.vela.ui.WeatherHazards
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The route check answers from memory: the warning was there, and the check waited for (and restarted on) outlines it did not need. */
class HazardFeedRouteTest {
    private val ring = listOf(LatLng(38.4, -121.9), LatLng(38.4, -121.5), LatLng(38.8, -121.5), LatLng(38.8, -121.9), LatLng(38.4, -121.9))
    private val route = listOf(LatLng(38.545, -121.74), LatLng(38.58, -121.49))
    private fun warning(id: String, zone: String) =
        Hazard(id, HazardSource.NWS, HazardKind.WINTER, HazardSeverity.EXTREME, "Blizzard Warning", zoneIds = listOf(zone))

    @After fun clear() {
        WeatherHazards.on.value = false
        HazardFeed.seedForTest(emptyList(), emptyList())
    }

    @Test fun aWarningInMemoryIsFoundAtOnceWhileOtherOutlinesAreMissing() {
        WeatherHazards.on.value = true
        val zone = HazardCacheCodec.DecodedZone("forecast/CAZ001", listOf(listOf(ring)), System.currentTimeMillis())
        HazardFeed.seedForTest(listOf(warning("far", "CAZ999"), warning("mine", "CAZ001")), listOf(zone))
        assertEquals("mine", HazardFeed.alertOnRoute(route)?.id)
        assertNull(HazardFeed.alertOnRoute(route.map { LatLng(it.lat + 3, it.lng) }))
    }

    @Test fun aWholeCountrysZonesInForceFitTheCache() {
        assertTrue(HazardFeed.MAX_CACHED_ZONES > 1528) // the zones in one winter day's list
    }
}
