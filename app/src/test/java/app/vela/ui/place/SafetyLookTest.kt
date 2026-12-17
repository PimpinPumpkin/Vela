package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.safety.SafetyAssessment
import app.vela.core.safety.SafetyCategory
import app.vela.core.safety.SafetyLevel
import app.vela.core.safety.SafetyNotice
import app.vela.core.safety.SafetyTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The safety surfaces' look decisions: parking-note tone, label colors, place line (fixtures: Sacramento). */
class SafetyLookTest {
    private fun notice(cat: SafetyCategory, level: SafetyLevel, count: Int) =
        SafetyNotice(cat, level, count, 10.0, 3.6, 0, null, "within 300 m", cat.headline, "text")

    private fun assessment(
        notices: List<SafetyNotice>,
        counts: Map<SafetyCategory, Int>,
        tier: SafetyTier? = null,
    ) = SafetyAssessment(
        center = LatLng(38.58, -121.49), sourceId = "test", attribution = "Test source",
        periodLabel = "Jan to Dec 2025", unitPhrase = "within 300 m", cityName = "Sacramento",
        notices = notices, counts = counts, busiest = null, exposureAdjusted = false,
        truncated = false, computedAtMs = 0L, tier = tier ?: SafetyTier.POINT,
    )

    @Test fun `levels map to red orange yellow and neutral`() {
        assertEquals(SafetyUiLogic.Tone.RED, SafetyUiLogic.tone(SafetyLevel.VERY_HIGH))
        assertEquals(SafetyUiLogic.Tone.ORANGE, SafetyUiLogic.tone(SafetyLevel.HIGH))
        assertEquals(SafetyUiLogic.Tone.YELLOW, SafetyUiLogic.tone(SafetyLevel.HIGHER))
        assertEquals(SafetyUiLogic.Tone.NEUTRAL, SafetyUiLogic.tone(SafetyLevel.NONE))
    }

    @Test fun `neutral has no color and the others differ in both themes`() {
        assertNull(SafetyUiLogic.toneArgb(SafetyUiLogic.Tone.NEUTRAL, true))
        for (dark in listOf(true, false)) {
            val c = listOf(SafetyUiLogic.Tone.RED, SafetyUiLogic.Tone.ORANGE, SafetyUiLogic.Tone.YELLOW).map { SafetyUiLogic.toneArgb(it, dark) }
            assertEquals(3, c.toSet().size)
            assertTrue(c.all { it != null })
        }
        assertNotEquals(SafetyUiLogic.toneArgb(SafetyUiLogic.Tone.RED, true), SafetyUiLogic.toneArgb(SafetyUiLogic.Tone.RED, false))
    }

    @Test fun `label colors are the sheet's own status tones per theme`() {
        assertEquals(0xFF81C995.toInt(), SafetyUiLogic.levelArgb(ShownLevel.LOW, true))
        assertEquals(0xFF188038.toInt(), SafetyUiLogic.levelArgb(ShownLevel.LOW, false))
        assertEquals(0xFFFDD663.toInt(), SafetyUiLogic.levelArgb(ShownLevel.MODERATE, true))
        assertEquals(0xFFE37400.toInt(), SafetyUiLogic.levelArgb(ShownLevel.MODERATE, false))
        assertEquals(0xFFF28B82.toInt(), SafetyUiLogic.levelArgb(ShownLevel.HIGH, true))
        assertEquals(0xFFD93025.toInt(), SafetyUiLogic.levelArgb(ShownLevel.HIGH, false))
        assertEquals(0xFF202124.toInt(), SafetyUiLogic.glyphArgb(true))
        assertEquals(0xFFFFFFFF.toInt(), SafetyUiLogic.glyphArgb(false))
    }

    @Test fun `the place line joins name and city once`() {
        assertEquals("Capitol Mall · Sacramento", SafetyUiLogic.placeLine("Capitol Mall", "Sacramento"))
        assertEquals("Sacramento", SafetyUiLogic.placeLine("Sacramento", "Sacramento"))
        assertEquals("Sacramento", SafetyUiLogic.placeLine("  ", "Sacramento"))
        assertEquals("", SafetyUiLogic.placeLine("", ""))
    }
}
