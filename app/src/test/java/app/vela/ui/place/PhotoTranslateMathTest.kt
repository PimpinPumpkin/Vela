package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoTranslateMathTest {
    @Test fun sweepProjectionRunsCornerToCorner() {
        assertEquals(0f, sweepProjection(0f, 0f), 0.001f)
        assertEquals(0.5f, sweepProjection(0.5f, 0.5f), 0.001f)
        assertEquals(1f, sweepProjection(1f, 1f), 0.001f)
    }

    @Test fun revealAlphaOrdersLinesBySweep() {
        assertEquals(0f, lineRevealAlpha(0f, 0f), 0.001f)
        assertEquals(1f, lineRevealAlpha(0f, 1f), 0.001f)
        assertEquals(1f, lineRevealAlpha(1f, 1f), 0.001f)
        assertTrue(lineRevealAlpha(0.2f, 0.5f) > lineRevealAlpha(0.8f, 0.5f))
    }

    @Test fun animationConstantsMatchSpec() {
        assertEquals(450, PhotoTranslateAnim.SWEEP_MS)
        assertEquals(120, PhotoTranslateAnim.LINE_FADE_MS)
        assertEquals(150, PhotoTranslateAnim.OFF_FADE_MS)
        assertEquals(0.12f, PhotoTranslateAnim.BAND_WIDTH, 0.001f)
        assertEquals(0.18f, PhotoTranslateAnim.BAND_ALPHA, 0.001f)
        assertEquals(0.08f, PhotoTranslateAnim.REPEAT_ALPHA, 0.001f)
    }
}
