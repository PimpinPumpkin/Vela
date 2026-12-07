package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Satellite cover past Esri's last level (issues #244, #1018). */
class SatDeepTest {
    /** The level MapLibre draws the base at, at [zoom]: a 256 px raster source is drawn at
     *  round(zoom + 1) (`coveringZoomLevel`, half away from zero), capped at the source's max. */
    private fun baseLevel(zoom: Float): Int = kotlin.math.floor(zoom + 1.5f).toInt().coerceAtMost(SatDeep.BASE_MAX)

    /** Zooms from 14 to 21 in hundredths. */
    private val zooms = (1400..2100).map { it / 100f }

    @Test fun `esri deeper than the base keeps its own level`() {
        for (lvl in 20..22) assertEquals(lvl, SatDeep.of(lvl))
    }

    @Test fun `esri ending at or below 19 asks for google from there`() {
        assertEquals(-19, SatDeep.of(19))
        assertEquals(-18, SatDeep.of(18))
        assertEquals(-17, SatDeep.of(17))
        assertEquals(-17, SatDeep.of(15)) // the probe's floor
    }

    @Test fun `google is opaque wherever the base asks for esri's missing level`() {
        for (top in 17..18) {
            val (from, to) = SatDeep.fade(SatDeep.of(top))
            assertTrue("top $top", from < to)
            for (z in zooms) if (baseLevel(z) > top) assertTrue("top $top at zoom $z", z >= to)
        }
        // The base asks for level 18 from zoom 16.5 and 19 from 17.5.
        assertEquals(18, baseLevel(16.5f))
        assertEquals(17, baseLevel(16.49f))
        assertEquals(19, baseLevel(17.5f))
        // At 19 the base stops at its own max and stretches, so the old window stays.
        assertEquals(18.6f to 19.6f, SatDeep.fade(SatDeep.of(19)))
        assertEquals(18.6f to 19.6f, SatDeep.fade(21))
    }

    @Test fun `without google esri's own last level is stretched instead`() {
        assertEquals(17, SatDeep.forStyle(-17, googleFree = true))
        assertEquals(18, SatDeep.forStyle(-18, googleFree = true))
        assertEquals(0, SatDeep.forStyle(-19, googleFree = true))
        assertEquals(21, SatDeep.forStyle(21, googleFree = true))
        assertEquals(-18, SatDeep.forStyle(-18, googleFree = false))
        // Esri's stretched level shows at once, before the base asks past it.
        for (top in 17..18) {
            val (from, to) = SatDeep.fade(top)
            assertEquals(from, to)
            for (z in zooms) if (baseLevel(z) > top) assertTrue("top $top at zoom $z", z >= from)
            // and not before the base draws that level itself
            assertEquals(top, baseLevel(from))
        }
    }
}
