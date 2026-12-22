package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A slow Nominatim must not eat the whole wait: Overpass starts after a short hedge delay. */
class AreaHedgeFootprintTest {
    private val berlin = LatLng(52.52, 13.40)
    private fun germany() = RemoteArea(
        listOf(LatLng(47.0, 6.0), LatLng(47.0, 15.0), LatLng(55.0, 15.0), LatLng(55.0, 6.0), LatLng(47.0, 6.0)),
        name = "Germany", typeText = "country",
    )

    @Test fun overpassAnswersWhileNominatimIsStillHanging() {
        val resolver = PlaceFootprint(FootprintSources(
            tile = { _, _, _ -> null }, nominatim = { _, _ -> null }, overpass = { _, _ -> null },
            nominatimArea = { _, _, _ -> delay(60_000); null },
            overpassArea = { _, _, _ -> listOf(germany()) },
        ))
        val t0 = System.currentTimeMillis()
        val out = runBlocking { resolver.resolve("k:de", "Germany", "Country", berlin) }
        val ms = System.currentTimeMillis() - t0
        assertNotNull(out.reason, out.footprint)
        assertEquals("overpass-area", out.footprint!!.source)
        assertTrue("took $ms ms", ms < 8_000)
    }

    @Test fun overpassIsNotAskedWhenNominatimAnswersAtOnce() {
        var op = 0
        val resolver = PlaceFootprint(FootprintSources(
            tile = { _, _, _ -> null }, nominatim = { _, _ -> null }, overpass = { _, _ -> null },
            nominatimArea = { _, _, _ -> listOf(germany()) },
            overpassArea = { _, _, _ -> op++; null },
        ))
        val out = runBlocking { resolver.resolve("k:de2", "Germany", "Country", berlin) }
        assertEquals("nominatim-area", out.footprint!!.source)
        assertEquals(0, op)
    }
}
