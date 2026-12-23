package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

/** The two lengths of the scale bar: the largest round ones that fit, feet or miles and meters or kilometers. */
class ScaleBarTest {
    private fun labels(maxMeters: Double) = niceScale(maxMeters).let { (over, under) -> listOf(over.second, under.second) }

    @Test fun roundLengthsOfBothUnits() {
        assertEquals(listOf("100 ft", "20 m"), labels(41.6))
        assertEquals(listOf("2000 ft", "500 m"), labels(999.0))
        assertEquals(listOf("2000 ft", "1 km"), labels(1609.0))
        assertEquals(listOf("1 mi", "2 km"), labels(2100.0))
        assertEquals(listOf("1 ft", "1 m"), labels(0.1))
        assertEquals(30.48, niceScale(41.6).first.first, 0.01)
    }
}
