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

    // ---- The floor for the arrow and the speed badge and limit sign ----

    private val least = CarScale.GLANCE_MIN

    @Test fun `a 120 dpi surface draws the arrow and the sign at their 160 dpi size`() {
        assertEquals(0.45f, CarScale.of(720, 825, 120), 1e-6f)
        assertEquals(0.6f, CarScale.glance(720, 825, 120, least), 1e-6f)
        // Under the least scale's density too.
        assertEquals(0.6f, CarScale.glance(720, 825, 72, least), 1e-6f)
    }

    @Test fun `at 160 dpi and above the floor changes nothing`() {
        val sizes = listOf(800 to 480, 800 to 400, 640 to 360, 1280 to 720, 1920 to 720, 1920 to 1080, 1080 to 1920, 720 to 825, 3840 to 2160)
        for ((w, h) in sizes) for (dpi in listOf(160, 180, 213, 240, 320, 480, 640)) {
            assertEquals("$w x $h at $dpi", CarScale.of(w, h, dpi), CarScale.glance(w, h, dpi, least), 0f)
        }
    }

    @Test fun `0 turns the floor off`() {
        assertEquals(CarScale.of(720, 825, 120), CarScale.glance(720, 825, 120, 0f), 0f)
        assertEquals(CarScale.of(720, 825, 120), CarScale.glance(720, 825, 120, -1f), 0f)
        assertEquals(CarScale.of(720, 825, 120), CarScale.glance(720, 825, 120, Float.NaN), 0f)
    }

    @Test fun `the floor never takes more of the screen than an 800 by 480 screen at 160 dpi`() {
        // 600 by 360 at 120 dpi is 480 dp short: 0.45 is already that share.
        assertEquals(0.45f, CarScale.glance(600, 360, 120, least), 1e-6f)
        // 720 by 540 at 120 dpi: raised to 0.6, under its 0.675 share.
        assertEquals(0.6f, CarScale.glance(720, 540, 120, least), 1e-6f)
        // A larger floor stops at the share: 0.9 on a 720 px short side, 0.6 on 480 px.
        assertEquals(0.9f, CarScale.glance(720, 825, 120, 1.2f), 1e-6f)
        assertEquals(0.6f, CarScale.glance(800, 480, 160, 1.2f), 1e-6f)
    }

    @Test fun `the floor stays between the least and the largest scale`() {
        assertEquals(CarScale.MIN, CarScale.glance(400, 240, 120, least), 1e-6f)
        assertEquals(CarScale.MAX, CarScale.glance(3840, 2160, 160, 5f), 1e-6f)
    }

    @Test fun `the floor's default is the 160 dpi scale`() {
        assertEquals(CarScale.of(800, 480, 160), CarScale.GLANCE_MIN, 0f)
    }
}
