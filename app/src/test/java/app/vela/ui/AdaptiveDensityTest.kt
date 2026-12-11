package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When the small-screen shrink applies ([AdaptiveDensity.scale]): the display decides, not the window. */
class AdaptiveDensityTest {
    @Test fun `a normal phone is left alone`() {
        assertNull(AdaptiveDensity.scale(411, 411))
    }

    @Test fun `a picture-in-picture window on a normal phone is not a small screen`() {
        assertNull(AdaptiveDensity.scale(152, 411))
    }

    @Test fun `a keypad phone shrinks to 360 dp`() {
        assertEquals(240f / 360f, AdaptiveDensity.scale(240, 240)!!, 1e-6f)
    }

    @Test fun `a narrow display keeps its own shrink inside a small window`() {
        assertEquals(308f / 360f, AdaptiveDensity.scale(152, 308)!!, 1e-6f)
    }

    @Test fun `an unreadable display falls back to the window`() {
        assertEquals(240f / 360f, AdaptiveDensity.scale(240, 0)!!, 1e-6f)
        assertNull(AdaptiveDensity.scale(0, 0))
    }
}
