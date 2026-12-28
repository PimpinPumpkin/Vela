package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

class StopLetterTest {
    @Test fun stopsAreLetteredFromTheFirstAfterTheStart() {
        assertEquals(listOf("A", "B", "Z", "Z"), listOf(1, 2, 26, 40).map(::stopLetter))
    }
}
