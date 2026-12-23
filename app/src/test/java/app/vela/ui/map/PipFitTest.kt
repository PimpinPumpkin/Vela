package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class PipFitTest {
    /** A text [wide] rooms wide on one line; it wraps without loss. */
    private fun fit(wide: Float, maxLines: Int, least: Float = 0.8f) = pipFit(maxLines, least) { lines, scale -> wide * scale <= lines }

    @Test fun aShortNameKeepsItsSize() = assertEquals(1 to 1f, fit(0.9f, 2))

    @Test fun aLongNameTakesASecondLineBeforeItShrinks() = assertEquals(2 to 1f, fit(1.8f, 2))

    @Test fun thenItShrinksOnlyAsFarAsNeeded() = assertEquals(2 to 0.92f, fit(2.15f, 2))

    @Test fun neverBelowTheFloor() {
        assertEquals(2 to 0.8f, fit(5f, 2))
        assertEquals(1 to 0.6f, fit(5f, 1, least = 0.6f))
    }
}
