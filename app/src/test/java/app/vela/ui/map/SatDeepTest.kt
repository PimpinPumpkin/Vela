package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Satellite cover past Esri's last level (issues #244, #1018). */
class SatDeepTest {
    @Test fun `esri deeper than the base keeps its own level`() {
        for (lvl in 20..22) assertEquals(lvl, SatDeep.of(lvl))
    }

    @Test fun `esri ending at or below 19 asks for google from there`() {
        assertEquals(-19, SatDeep.of(19))
        assertEquals(-18, SatDeep.of(18))
        assertEquals(-17, SatDeep.of(17))
        assertEquals(-17, SatDeep.of(15)) // the probe's floor
    }

    @Test fun `google is opaque before the base asks for esri's missing level`() {
        // The base asks for level T+1 from zoom T+0.5.
        for (top in 17..18) {
            val (from, to) = SatDeep.fade(SatDeep.of(top))
            assertTrue("top $top", to <= top + 0.5f)
            assertTrue("top $top", from < to)
        }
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
        // Esri's stretched level shows at once, from just before the base asks past it.
        val (from, to) = SatDeep.fade(17)
        assertEquals(from, to)
        assertTrue(from < 17.5f)
    }
}
