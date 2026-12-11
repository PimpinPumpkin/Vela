package app.vela.car

import org.junit.Assert.assertEquals
import org.junit.Test

/** The car overlays' one size rule: the host's density, as its own cards scale. */
class CarScaleTest {
    @Test fun `the overlays follow the host's density`() {
        assertEquals(0.6f, CarScale.of(1280, 720, 160), 1e-6f)
        assertEquals(0.6f, CarScale.of(1920, 1080, 160), 1e-6f)
        assertEquals(0.6f, CarScale.of(1080, 1920, 160), 1e-6f)
        // A 720 by 825 surface lent at 120 dpi: three quarters, as the host's cards.
        assertEquals(0.45f, CarScale.of(720, 825, 120), 1e-6f)
        assertEquals(0.9f, CarScale.of(1920, 720, 240), 1e-6f)
    }

    @Test fun `the size of the surface alone changes nothing at one density`() {
        assertEquals(CarScale.of(800, 480, 160), CarScale.of(1920, 1080, 160), 1e-6f)
    }

    @Test fun `a screen under 480 dp on its short side takes them smaller in proportion`() {
        // 800 by 480 at 240 dpi is 320 dp tall: no larger on the screen than at 160 dpi.
        assertEquals(0.6f, CarScale.of(800, 480, 240), 1e-6f)
        assertEquals(0.5f, CarScale.of(800, 400, 160), 1e-6f)
    }

    @Test fun `held between the floor and the ceiling`() {
        assertEquals(CarScale.MIN, CarScale.of(720, 825, 72), 1e-6f)
        assertEquals(CarScale.MAX, CarScale.of(3840, 2160, 640), 1e-6f)
    }

    @Test fun `no density reads as 160 dpi`() {
        assertEquals(0.6f, CarScale.of(1280, 720, 0), 1e-6f)
    }
}
