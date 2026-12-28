package app.vela.ui.map.transit3d

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The vehicle pass on a still camera: skipped only while armed and younger than a quarter second. */
class IdlePassTest {
    @Test
    fun `an armed pass inside the interval is skipped`() {
        assertTrue(IdlePass.skip(true, 0L))
        assertTrue(IdlePass.skip(true, 249L))
    }

    @Test
    fun `the pass runs once the interval is up`() {
        assertFalse(IdlePass.skip(true, IdlePass.IDLE_PASS_MS))
        assertFalse(IdlePass.skip(true, 5_000L))
    }

    @Test
    fun `a disarmed pass always runs`() {
        assertFalse(IdlePass.skip(false, 0L))
        assertFalse(IdlePass.skip(false, 100L))
    }

    @Test
    fun `a clock that went backwards runs the pass`() {
        assertFalse(IdlePass.skip(true, -1L))
    }
}
