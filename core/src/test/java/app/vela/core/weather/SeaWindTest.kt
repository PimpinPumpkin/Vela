package app.vela.core.weather

import app.vela.core.weather.SeaWind.Kind
import app.vela.core.weather.SeaWind.Variant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Trimmed from a real api.open-meteo.com reply for Santa Monica (2026-11-30). */
private const val SANTA_MONICA = """{"latitude":34.011898,"longitude":-118.487366,"timezone":"America/Los_Angeles",
"current_units":{"wind_speed_10m":"km/h","wind_direction_10m":"°","wind_gusts_10m":"km/h","uv_index":""},
"current":{"time":"2026-11-30T12:30","interval":900,"wind_speed_10m":5.7,"wind_direction_10m":112,"wind_gusts_10m":6.8,"uv_index":3.00}}"""

class SeaWindTest {
    private fun cond(kmh: Double? = 14.0, dir: Double? = 45.0, gust: Double? = null, uv: Double? = 7.0) =
        SeaConditions(18.0, null, null, null, null, null, null, 0.0, 0.0, windKmh = kmh, windDirDeg = dir, gustKmh = gust, uv = uv)

    @Test fun parsesRealReply() {
        val n = SeaWind.parse(SANTA_MONICA)!!
        assertEquals(5.7, n.windKmh!!, 0.0); assertEquals(112.0, n.dirDeg!!, 0.0)
        assertEquals(6.8, n.gustKmh!!, 0.0); assertEquals(3.0, n.uv!!, 0.0)
        assertNull(SeaWind.parse("{}")); assertNull(SeaWind.parse("nope"))
        assertTrue(SeaWind.url(34.0119, -118.4874).contains("latitude=34.01&longitude=-118.49&current=wind_speed_10m"))
    }

    @Test fun uvBands() {
        val want = mapOf(0.0 to "Low", 2.4 to "Low", 2.6 to "Moderate", 5.0 to "Moderate", 6.0 to "High", 7.4 to "High", 8.0 to "Very high", 10.0 to "Very high", 11.0 to "Extreme", 14.0 to "Extreme")
        for ((uv, b) in want) assertEquals("$uv", b, SeaWind.uvBand(uv))
        assertEquals("UV 7 · High", SeaWind.uvLabel(7.0, true))
        assertEquals("UV 7", SeaWind.uvLabel(7.0, false))
        assertEquals("UV 0", SeaWind.uvLabel(0.0, true))
        assertEquals("UV 0", SeaWind.uvLabel(0.2, true))
    }

    @Test fun gustRule() {
        assertTrue(SeaWind.gustShown(20.0, 31.0))
        assertFalse(SeaWind.gustShown(20.0, 30.0)) // not above 30
        assertFalse(SeaWind.gustShown(25.0, 35.0)) // under 1.5 times
        assertTrue(SeaWind.gustShown(24.0, 36.0))
    }

    @Test fun unitsRoundingAndCompass() {
        assertEquals("14 km/h", SeaWind.speed(14.4, false))
        assertEquals("9 mph", SeaWind.speed(14.4, true))
        assertEquals("N", SeaWind.compass(359.0)); assertEquals("NE", SeaWind.compass(45.0))
        assertEquals("E", SeaWind.compass(112.0)); assertEquals("W", SeaWind.compass(270.0))
        val full = Variant(gust = true, uvBand = true, windDir = true)
        assertEquals("9 mph NE gusts 28", SeaWind.windLabel(cond(gust = 45.0), true, full))
        assertEquals("14 km/h NE", SeaWind.windLabel(cond(gust = 20.0), false, full))
    }

    @Test fun dropOrderGustThenBandThenDirection() {
        val c = cond(gust = 45.0)
        val texts = SeaWind.FIT_ORDER.map { v -> SeaWind.items(c, "18°", false, v).joinToString(" | ") { it.text } }
        assertEquals("18° | 14 km/h NE gusts 45 | UV 7 · High", texts[0])
        assertEquals("18° | 14 km/h NE | UV 7 · High", texts[1])
        assertEquals("18° | 14 km/h NE | UV 7", texts[2])
        assertEquals("18° | 14 km/h | UV 7", texts[3])
        assertEquals(SeaWind.FIT_ORDER[2], SeaWind.pickFit { it.uvBand.not() && it.windDir })
        assertEquals(SeaWind.FIT_ORDER[3], SeaWind.pickFit { false }) // never drops a number
        assertEquals(SeaWind.FIT_ORDER[0], SeaWind.pickFit { true })
    }

    @Test fun missingItemsAreOmitted() {
        assertEquals(listOf(Kind.WIND), SeaWind.items(cond(uv = null), null, false, SeaWind.FIT_ORDER[0]).map { it.kind })
        assertEquals(listOf(Kind.WATER, Kind.UV), SeaWind.items(cond(kmh = null), "18°", false, SeaWind.FIT_ORDER[0]).map { it.kind })
    }
}
