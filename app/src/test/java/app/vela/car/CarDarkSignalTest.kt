package app.vela.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarDarkSignalTest {
    @Test
    fun `keeps base theme at night until head unit changes`() {
        val signal = CarDarkSignal()
        assertNull(signal.observe(false))
        assertNull(signal.observe(false))
        assertEquals(true, signal.observe(true))
        assertEquals(false, signal.observe(false))
        assertEquals(true, signal.observe(true))
    }

    @Test
    fun `switches dark in tunnel and back to light on exit`() {
        val signal = CarDarkSignal()
        assertNull(signal.observe(false))
        assertEquals(true, signal.observe(true))
        assertEquals(false, signal.observe(false))
    }

    @Test
    fun `reset waits for next change in a new session`() {
        val signal = CarDarkSignal()
        assertNull(signal.observe(false))
        assertEquals(true, signal.observe(true))
        signal.reset()
        assertNull(signal.observe(false))
        assertNull(signal.observe(false))
        assertEquals(true, signal.observe(true))
    }
}
