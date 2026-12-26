package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

/** The flat pictures cut from the panorama on screen. */
class StreetViewDatesTest {
    @Test fun theMiddleOfTheCutIsWhereTheViewLooks() {
        val (u, v) = panoramaPoint(0.5, 0.5, headingDeg = 100.0, yawDeg = 190.0, pitchDeg = 0.0, vDeg = 60.0, aspect = 1.4)
        assertEquals(0.75, u, 1e-9); assertEquals(0.5, v, 1e-9)
        val (u2, v2) = panoramaPoint(0.5, 0.5, headingDeg = 350.0, yawDeg = 80.0, pitchDeg = -18.0, vDeg = 60.0, aspect = 1.4)
        assertEquals("over the seam", 0.75, u2, 1e-9); assertEquals("down is lower on the picture", 0.6, v2, 1e-9)
    }

    @Test fun theEdgesOfTheCutAreItsAngles() {
        assertEquals(0.5 - 30.0 / 180, panoramaPoint(0.5, 0.0, 0.0, 0.0, 0.0, 60.0, 1.0).second, 1e-9)
        assertEquals(0.5 + 30.0 / 360, panoramaPoint(1.0, 0.5, 0.0, 0.0, 0.0, 60.0, 1.0).first, 1e-9)
        assertEquals(75.0, topToBottomDeg(75f, 1f), 1e-4)
    }
}
