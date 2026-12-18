package app.vela.ui.place

import app.vela.core.safety.RelativeBand
import app.vela.core.safety.SafetyPageModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-crime-tape-1205: the holographic tape shows only on the row's worst state, and the title stays at 4.5:1 on every backdrop it can sit on. */
class SafetyTapeTest {
    private fun lum(argb: Int): Double {
        fun ch(v: Int): Double { val c = v / 255.0; return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch((argb shr 16) and 0xFF) + 0.7152 * ch((argb shr 8) and 0xFF) + 0.0722 * ch(argb and 0xFF)
    }

    private fun contrast(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }

    @Test fun `a comparison row shows the tape only for much higher`() {
        for (level in ShownLevel.entries) {
            for (band in RelativeBand.entries) {
                assertEquals("neutral $level $band", band == RelativeBand.MUCH_HIGHER, SafetyTape.shows(level, neutral = true, band = band))
            }
            assertFalse("neutral $level with no band", SafetyTape.shows(level, neutral = true, band = null))
        }
    }

    @Test fun `an absolute row shows the tape only for High`() {
        for (band in RelativeBand.entries + listOf(null)) {
            assertFalse(SafetyTape.shows(ShownLevel.LOW, neutral = false, band = band))
            assertFalse(SafetyTape.shows(ShownLevel.MODERATE, neutral = false, band = band))
            assertTrue(SafetyTape.shows(ShownLevel.HIGH, neutral = false, band = band))
        }
    }

    @Test fun `the tape starts at 2_5 times the reference where the words read N times`() {
        assertEquals(2.5, RelativeBand.HIGHER_BELOW, 0.0)
        assertEquals(RelativeBand.HIGHER, RelativeBand.of(2.4999))
        assertEquals(RelativeBand.MUCH_HIGHER, RelativeBand.of(2.5))
        assertFalse(SafetyTape.shows(ShownLevel.HIGH, neutral = true, band = RelativeBand.of(2.4999)))
        assertTrue(SafetyTape.shows(ShownLevel.HIGH, neutral = true, band = RelativeBand.of(2.5)))
        assertTrue(SafetyPageModels.comparisonText(2.4999, "x").startsWith("Twice"))
        assertTrue(SafetyPageModels.comparisonText(2.5, "x").endsWith("times x"))
        assertFalse(SafetyTape.shows(ShownLevel.HIGH, neutral = true, band = RelativeBand.of(1.7)))
    }

    @Test fun `the title holds 4_5 to 1 on every backdrop of the tape in both themes`() {
        for (dark in listOf(false, true)) {
            val backdrops = SafetyTape.worstCaseBackdrops(dark)
            assertTrue(backdrops.isNotEmpty())
            for (bg in backdrops) {
                assertTrue("much higher title, dark=$dark, bg=${Integer.toHexString(bg)}", contrast(SafetyTape.titleArgb(neutral = true, dark = dark), bg) >= 4.5)
                assertTrue("high title, dark=$dark, bg=${Integer.toHexString(bg)}", contrast(SafetyTape.titleArgb(neutral = false, dark = dark), bg) >= 4.5)
            }
        }
    }

    @Test fun `the tape row titles are the plain row colors or a deeper step of them`() {
        // Dark keeps the plain row's colors; light is darker than the plain row's so it still reads on the yellow band.
        assertEquals(SafetyUiLogic.bandTintArgb(RelativeBand.MUCH_HIGHER, true), SafetyTape.titleArgb(neutral = true, dark = true))
        assertEquals(SafetyUiLogic.levelTintArgb(ShownLevel.HIGH, true), SafetyTape.titleArgb(neutral = false, dark = true))
        assertTrue(lum(SafetyTape.titleArgb(neutral = true, dark = false)) < lum(SafetyUiLogic.bandTintArgb(RelativeBand.MUCH_HIGHER, false)!!))
        assertTrue(lum(SafetyTape.titleArgb(neutral = false, dark = false)) < lum(SafetyUiLogic.levelTintArgb(ShownLevel.HIGH, false)))
    }

    @Test fun `the band alpha is 18 to 25 percent in light and quieter in dark`() {
        assertTrue(SafetyTape.LIGHT.fill in 0.18f..0.25f)
        assertTrue(SafetyTape.DARK.fill < SafetyTape.LIGHT.fill)
        assertTrue(SafetyTape.DARK.glow < SafetyTape.LIGHT.glow)
        assertTrue(SafetyTape.SHIMMER_MS <= 800)
    }
}
