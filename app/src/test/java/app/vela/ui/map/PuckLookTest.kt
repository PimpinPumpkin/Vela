package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The location dot's shapes, in pixels at a density of 1.75. */
class PuckLookTest {
    private val density = 1.75
    private val lat = 38.5

    /** Degrees clockwise from up of a point (x right, y down). */
    private fun bearing(p: Pair<Double, Double>) = (Math.toDegrees(Math.atan2(p.first, -p.second)) + 360.0) % 360.0
    private fun dist(p: Pair<Double, Double>) = Math.hypot(p.first, p.second)

    @Test fun theArrowheadPointsWhereThePhonePoints() {
        for (heading in listOf(0.0, 90.0, 215.0)) {
            val (tip, right, left) = PuckLook.arrowhead(heading)
            assertEquals(heading, bearing(tip), 1e-6)
            assertEquals((heading + PuckLook.ARROW_HALF_DEG) % 360.0, bearing(right), 1e-6)
            assertEquals((heading - PuckLook.ARROW_HALF_DEG + 360.0) % 360.0, bearing(left), 1e-6)
        }
        val (up, _, _) = PuckLook.arrowhead(0.0)
        assertTrue("up is negative y", up.second < 0.0)
        assertTrue("90 degrees is to the right", PuckLook.arrowhead(90.0)[0].first > 0.0)
    }

    @Test fun theArrowheadIsDetachedFromTheRing() {
        val (tip, right, left) = PuckLook.arrowhead(0.0)
        assertEquals(43.0, dist(tip) * density, 0.5)
        assertEquals(25.5, (right.first - left.first) * density, 0.6)
        val ringOutside = (PuckLook.CORE_RADIUS_DP + PuckLook.RING_DP) * density
        assertTrue("a gap between the ring and the arrowhead", PuckLook.ARROW_BACK_DP * density > ringOutside + 5.0)
    }

    @Test fun theAccuracyRadiusIsTheTrueOneWithoutAFloor() {
        assertEquals(375.0, PuckLook.accuracyRadiusDp(100f, 17.0, lat) * density, 5.0)
        assertEquals(37.7, PuckLook.accuracyRadiusDp(5f, 18.0, lat) * density, 0.7)
        assertEquals("1 m stays 1 m", 3.75, PuckLook.accuracyRadiusDp(1f, 17.0, lat) * density, 0.05)
        assertEquals("doubles per zoom level", 2.0, PuckLook.accuracyRadiusDp(5f, 18.0, lat) / PuckLook.accuracyRadiusDp(5f, 17.0, lat), 1e-9)
    }

    @Test fun theAccuracyCircleHidesUnderTheDot() {
        val from = PuckLook.accuracyFromZoom(5f, lat)
        assertEquals(PuckLook.ACCURACY_MIN_DP, PuckLook.accuracyRadiusDp(5f, from, lat), 1e-6)
        assertTrue("5 m: hidden at z17, drawn at z18", from > 17.0 && from < 18.0)
        assertTrue("100 m shows from far out", PuckLook.accuracyFromZoom(100f, lat) < 14.0)
        assertTrue("it starts outside the ring", PuckLook.ACCURACY_MIN_DP > PuckLook.CORE_RADIUS_DP + PuckLook.RING_DP)
    }

    @Test fun aNewRadiusIsDrawnOnlyWhenItDiffers() {
        assertFalse(PuckLook.accuracyChanged(null, null))
        assertTrue(PuckLook.accuracyChanged(null, 5f))
        assertTrue(PuckLook.accuracyChanged(5f, null))
        assertFalse(PuckLook.accuracyChanged(5f, 5.4f))
        assertTrue(PuckLook.accuracyChanged(5f, 7f))
        assertFalse(PuckLook.accuracyChanged(100f, 104f))
        assertTrue(PuckLook.accuracyChanged(100f, 106f))
    }
}
