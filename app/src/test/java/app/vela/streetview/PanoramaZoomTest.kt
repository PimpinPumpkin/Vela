package app.vela.streetview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanoramaZoomTest {
    private fun to(fov: Float, nx: Float, ny: Float) = PanoramaView.zoomTarget(fov, 0f, nx, ny, 0.5f)

    @Test fun aDoubleTapGoesInAndTheNextOneOut() {
        val near = to(75f, 0f, 0f).fovDeg
        assertTrue(near < 75f)
        assertEquals(75f, to(near, 0f, 0f).fovDeg, 0f)
        assertEquals(near, to(100f, 0f, 0f).fovDeg, 0f)
    }

    @Test fun theTappedPointStaysUnderTheFinger() {
        val z = to(75f, 0.8f, 0f)
        fun angle(fov: Float) = Math.atan(0.8 * Math.tan(Math.toRadians(fov / 2.0)))
        assertEquals(angle(75f), z.dYaw + angle(z.fovDeg), 1e-6)
        assertEquals(0f, z.dPitch, 0f)
        assertTrue(to(75f, 0f, 0.5f).dPitch > 0f)
        assertTrue(to(75f, -0.5f, 0f).dYaw < 0f)
        assertEquals(0f, to(75f, 0f, 0f).dYaw, 0f)
    }
}
