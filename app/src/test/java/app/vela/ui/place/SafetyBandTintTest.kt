package app.vela.ui.place

import app.vela.core.safety.RelativeBand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-safetytint-1202: a comparison row's colors per band, never the red of an absolute High. */
class SafetyBandTintTest {
    private fun lum(argb: Int): Double {
        fun ch(v: Int): Double { val c = v / 255.0; return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch((argb shr 16) and 0xFF) + 0.7152 * ch((argb shr 8) and 0xFF) + 0.0722 * ch(argb and 0xFF)
    }

    private fun contrast(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }

    @Test fun `each band has its own look and about stays neutral`() {
        for (dark in listOf(true, false)) {
            assertNull(SafetyUiLogic.bandTintArgb(RelativeBand.ABOUT, dark))
            assertEquals(SafetyUiLogic.levelTintArgb(ShownLevel.LOW, dark), SafetyUiLogic.bandTintArgb(RelativeBand.LOWER, dark))
            assertEquals(SafetyUiLogic.levelTintArgb(ShownLevel.MODERATE, dark), SafetyUiLogic.bandTintArgb(RelativeBand.HIGHER, dark))
            val much = SafetyUiLogic.bandTintArgb(RelativeBand.MUCH_HIGHER, dark)!!
            assertNotEquals(SafetyUiLogic.bandTintArgb(RelativeBand.HIGHER, dark), much)
            assertNotEquals(SafetyUiLogic.levelTintArgb(ShownLevel.HIGH, dark), much)
        }
    }

    @Test fun `the much higher orange reads at 4_5 to 1 on the info card in both themes`() {
        assertTrue(contrast(SafetyUiLogic.bandTintArgb(RelativeBand.MUCH_HIGHER, false)!!, 0xFFEFF5F6.toInt()) >= 4.5)
        assertTrue(contrast(SafetyUiLogic.bandTintArgb(RelativeBand.MUCH_HIGHER, true)!!, 0xFF1A2122.toInt()) >= 4.5)
    }
}
