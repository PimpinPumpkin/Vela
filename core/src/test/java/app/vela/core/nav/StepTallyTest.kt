package app.vela.core.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StepTallyTest {
    @Test fun theFirstReadingIsWhereTheWalkStartsFrom() {
        val t = StepTally()
        assertNull(t.current)
        assertEquals(0L, t.read(48_213))
        assertEquals(37L, t.read(48_250))
        assertEquals(37L, t.current)
    }

    @Test fun aRestartedPhoneKeepsWhatWasCounted() {
        val t = StepTally().apply { read(100); read(150) }
        assertEquals(50L, t.read(4))
        assertEquals(56L, t.read(10))
    }

    @Test fun aSecondWalkStartsAtNothing() {
        val t = StepTally().apply { read(100); read(150); start() }
        assertNull(t.current)
        assertEquals(0L, t.read(150))
    }
}
