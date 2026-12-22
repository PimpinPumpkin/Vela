package app.vela.parking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SignReaderTest {
    @Test fun aSignIsToldFromNoiseByItsWords() {
        assertTrue(SignReader.hits("2 HOUR PARKING 8AM TO 6PM MONDAY TO FRIDAY") >= 4)
        assertEquals(0, SignReader.hits("lIl| ~ rn vv 7"))
        assertEquals("a word counts once", 1, SignReader.hits("parking PARKING Parking"))
    }
}
