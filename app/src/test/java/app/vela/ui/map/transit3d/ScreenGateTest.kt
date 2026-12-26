package app.vela.ui.map.transit3d

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which vehicles can make an overlay frame count as changed: the screen plus a margin. */
class ScreenGateTest {
    @Test
    fun `a point on the screen counts`() {
        assertTrue(ScreenGate.visible(720.0, 1480.0, 1440.0, 2960.0))
        assertTrue(ScreenGate.visible(0.0, 0.0, 1440.0, 2960.0))
    }

    @Test
    fun `a point just outside inside the margin still counts`() {
        assertTrue(ScreenGate.visible(-100.0, 1000.0, 1440.0, 2960.0))
        assertTrue(ScreenGate.visible(1440.0 + 400.0, 1000.0, 1440.0, 2960.0))
    }

    @Test
    fun `a point far outside does not`() {
        assertFalse(ScreenGate.visible(-1000.0, 1000.0, 1440.0, 2960.0))
        assertFalse(ScreenGate.visible(700.0, 2960.0 + 600.0, 1440.0, 2960.0))
    }
}
