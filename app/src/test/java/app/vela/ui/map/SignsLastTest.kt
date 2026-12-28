package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignsLastTest {
    @Test fun `signs wait until ground is drawn, six seconds at most`() {
        assertFalse(SignsLast.over(0L) { false })
        assertTrue(SignsLast.over(40L) { true })
        assertFalse(SignsLast.over(5_999L) { false })
        assertTrue(SignsLast.over(6_000L) { false })
    }

    @Test fun `only a flight from far out comes down, and once`() {
        val flight = FarFlight()
        // Davis to London: out to the continent, then down.
        val zooms = listOf(15.0, 11.0, 6.0, 4.0, 7.9, 9.5, 10.9, 11.2, 13.0, 15.0)
        assertEquals(listOf(11.2), zooms.filter { flight.landed(it) })
    }

    @Test fun `a drag, a short flight and a way back hold nothing`() {
        val flight = FarFlight()
        assertFalse(listOf(15.0, 12.0, 9.0, 8.0, 11.0, 16.0).any { flight.landed(it) })
    }
}
