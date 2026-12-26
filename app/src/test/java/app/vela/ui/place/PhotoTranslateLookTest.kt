package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoTranslateLookTest {
    // Width model: 0.5 px per size unit per character.
    private val measure: (String, Float) -> Float = { s, px -> s.length * px * 0.5f }

    @Test fun bannerGetsOwnTierAtLeastTwiceBodySize() {
        val body = (0 until 3).map { TierLineInput(20f, 18f, 18f, 1) }
        val banner = TierLineInput(60f, 55f, 55f, 1)
        val sizes = tierFontSizes(body + banner)
        assertTrue("banner ${sizes[3]} body ${sizes[0]}", sizes[3] >= 2f * sizes[0])
    }

    @Test fun fittingLineStaysOneLineAtTier() {
        val fit = fitLineText("Open daily", 20f, 40f, 200f, measure)!!
        assertEquals(listOf("Open daily"), fit.parts)
        assertEquals(20f, fit.sizePx, 0.001f)
    }

    @Test fun overflowingLineWrapsToTwoLinesWithinHeight() {
        val text = "Welcome to the old town tavern"
        val fit = fitLineText(text, 30f, 50f, 200f, measure)!!
        assertEquals(2, fit.parts.size)
        assertTrue(fit.parts.all { measure(it, fit.sizePx) <= 200f })
        assertTrue("two lines must fit the one-line height budget", 2 * fit.sizePx <= 50f)
        assertTrue(fit.parts.none { it.contains("\u2026") })
    }

    @Test fun lineThatCannotFitIsLeftUntranslated() {
        assertNull(fitLineText("Supercalifragilisticexpialidocious", 30f, 50f, 100f, measure))
        assertNull(fitLineText("   ", 30f, 50f, 100f, measure))
    }

    @Test fun neverDotsOnly() {
        for (w in listOf(5f, 40f, 90f, 300f)) {
            val fit = fitLineText("Grand opening sale this week", 40f, 60f, w, measure)
            if (fit != null) assertTrue(fit.parts.all { p -> p.any { it.isLetter() } })
        }
    }

    @Test fun patchRingStaysInsideABigBanner() {
        assertEquals(2, patchRingPx(4f))
        assertEquals(PATCH_RING_MAX_PX, patchRingPx(400f))
    }
}
