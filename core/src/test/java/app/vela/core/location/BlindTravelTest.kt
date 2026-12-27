package app.vela.core.location

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlindTravelTest {
    @After fun dials() { app.vela.core.config.TuneOverride.reader = null }

    /** A drive whose sensor tells moving from standing: a minute at 20 m/s, shaking. */
    private fun driven(stillEvery: Int = 0) = BlindTravel().apply {
        for (i in 1..60) second(still = stillEvery > 0 && i % stillEvery == 0, fixSpeedMps = 20.0)
    }

    private fun BlindTravel.run(seconds: Int, still: Boolean = false): Double? {
        var last: Double? = null
        repeat(seconds) { second(still, null); next(1.0)?.let { last = it.alongM } }
        return last
    }

    @Test fun `the speed is kept, counted from the last fix`() {
        val b = driven()
        b.start(500.0, 100_000.0, 20.0, 4.5)
        assertEquals(500.0 + 20.0 * 124.5, b.run(120)!!, 1.0)
    }

    @Test fun `a car standing in the tunnel stops the estimate, and it goes on when the car does`() {
        val b = driven()
        b.start(0.0, 100_000.0, 20.0, 4.0)
        b.run(20)
        b.run(40, still = true)
        assertTrue(b.atRest)
        val stood = b.next(1.0)!!
        assertEquals("the speed shown is 0", 0.0, stood.speedMps, 0.0)
        // 24 s to the stop and up to 8 more before the window says so.
        assertTrue("stood at ${stood.alongM}", stood.alongM in 20.0 * 24..20.0 * 33)
        // Moving again: 3 s until the window says so, then up from a standstill, 1 m/s a second.
        assertEquals(stood.alongM + (1..8).sum(), b.run(10)!!, 1.0)
        assertEquals(20.0, b.run(30)!!.let { b.next(1.0)!!.speedMps }, 0.01)
    }

    @Test fun `with the ramp off it goes on at the whole speed at once`() {
        app.vela.core.config.TuneOverride.reader = { key -> if (key == "tunnelRampMps2") 0.0 else null }
        val b = driven()
        b.start(0.0, 100_000.0, 20.0, 4.0)
        b.run(20)
        val stood = b.run(40, still = true)!!
        assertEquals(stood + 20.0 * 8, b.run(10)!!, 1.0)
    }

    @Test fun `a sensor that reads at rest in a moving car is not believed`() {
        val b = BlindTravel()
        repeat(60) { b.second(still = true, fixSpeedMps = 25.0) }
        b.start(0.0, 100_000.0, 25.0, 4.0)
        assertFalse(b.atRest)
        assertEquals(25.0 * 64, b.run(60, still = true)!!, 1.0)
    }

    @Test fun `it waits at the turn and at its limit`() {
        val b = driven()
        b.start(0.0, 300.0, 20.0, 4.0)
        assertEquals(300.0, b.run(60)!!, 0.01)
        b.second(false, null)
        assertNull(b.next(1.0))
        app.vela.core.config.TuneOverride.reader = { key -> if (key == "tunnelMaxM") 1_000.0 else null }
        b.start(0.0, 100_000.0, 20.0, 4.0)
        assertEquals(1_000.0, b.run(600)!!, 21.0)
    }

    @Test fun `a new line under the car carries the estimate on`() {
        val b = driven()
        b.start(2_000.0, 5_000.0, 20.0, 4.0)
        b.run(10)
        b.onto(0.0, 5_000.0)
        assertEquals(200.0, b.run(10)!!, 0.01)
        b.stop()
        assertNull(b.next(1.0))
        assertFalse(b.running)
    }

    @Test fun `with the dial off the speed fades as it did`() {
        app.vela.core.config.TuneOverride.reader = { key -> if (key == "tunnelHold") 0.0 else null }
        val b = driven()
        b.start(0.0, 100_000.0, 20.0, 4.0)
        val m = b.run(120)
        assertNotNull(m)
        assertEquals(20.0 * 60 * (1 - Math.exp(-2.0)), m!!, 20.0)
    }
}
