package app.vela.core.location

import org.junit.Assert.assertEquals
import org.junit.Test

class SensorPacingTest {
    @Test fun aStepOf20MsTurnsAsFarAsBefore() {
        assertEquals(0.12f, HeadingProvider.smoothK(HeadingProvider.NOMINAL_STEP_S), 0.002f)
    }

    @Test fun twoShortStepsTurnAsFarAsOneLongOne() {
        val half = HeadingProvider.smoothK(0.025f)
        assertEquals(HeadingProvider.smoothK(0.05f), half + (1 - half) * half, 1e-5f)
    }
}
