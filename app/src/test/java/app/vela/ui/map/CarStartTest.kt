package app.vela.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarStartTest {
    @Test fun `a drive with no phone start pending is the car screen's`() {
        assertTrue(startedOnCar(phoneStartPending = false, replaying = false))
    }

    @Test fun `a phone start, a simulated drive and a replay are not`() {
        assertFalse(startedOnCar(phoneStartPending = true, replaying = false))
        assertFalse(startedOnCar(phoneStartPending = false, replaying = true))
    }
}
