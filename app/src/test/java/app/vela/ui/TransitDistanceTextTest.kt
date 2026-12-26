package app.vela.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** Transit legs arrive with Google's own distance wording; it must follow the Units setting. */
class TransitDistanceTextTest {
    private val saved = Units.imperial.value
    @After fun restore() { Units.imperial.value = saved }

    @Test fun `imperial setting turns metric text into miles and feet`() {
        Units.imperial.value = true
        assertEquals("3.6 mi", transitDistanceText("5.8 km"))
        assertEquals("0.3 mi", transitDistanceText("450 m"))
        assertEquals("200 ft", transitDistanceText("60 m"))
        assertEquals("1.2 mi", transitDistanceText("1,9 km"))
    }

    @Test fun `metric setting turns miles and feet into kilometers and meters`() {
        Units.imperial.value = false
        assertEquals("24.1 km", transitDistanceText("15.0 miles"))
        assertEquals("483 m", transitDistanceText("0.3 mi"))
        assertEquals("30 m", transitDistanceText("100 ft"))
    }

    @Test fun `text already in the chosen system or not a distance is left alone`() {
        Units.imperial.value = true
        assertEquals("0.3 mi", transitDistanceText("0.3 mi"))
        assertEquals("15.0 miles", transitDistanceText("15.0 miles"))
        Units.imperial.value = false
        assertEquals("5.8 km", transitDistanceText("5.8 km"))
        assertEquals("Nearby", transitDistanceText("Nearby"))
    }
}
