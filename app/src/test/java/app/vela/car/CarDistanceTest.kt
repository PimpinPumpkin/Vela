package app.vela.car

import androidx.car.app.model.Distance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Car distances (issue #1091): miles and kilometers go as the units that always show the tenth,
 * so a turn a quarter mile off can never read "0 mi"; feet and meters keep their steps.
 */
class CarDistanceTest {
    private fun car(meters: Double, imperial: Boolean = true) = ManeuverMapper.carDistance(meters, imperial)

    @Test fun `a quarter mile out is 0 point 3 mi in the unit that keeps the tenth`() {
        val d = car(0.27 * 1609.344)
        assertEquals(Distance.UNIT_MILES_P1, d.displayUnit)
        assertEquals(0.3, d.displayDistance, 1e-9)
    }

    @Test fun `every mile value keeps the tenth and none reads under 0 point 2`() {
        var m = 0.0
        while (m < 20_000.0) {
            val d = car(m)
            if (d.displayUnit == Distance.UNIT_MILES_P1) assertTrue("$m m -> ${d.displayDistance} mi", d.displayDistance >= 0.2)
            else assertEquals("$m m", Distance.UNIT_FEET, d.displayUnit)
            m += 7.0
        }
    }

    @Test fun `feet below 1000 ft in steps of 10 then 50, 0 allowed at the turn`() {
        assertEquals(Distance.UNIT_FEET, car(950 / 3.28084).displayUnit)
        assertEquals(950.0, car(950 / 3.28084).displayDistance, 1e-9)
        assertEquals(60.0, car(57 / 3.28084).displayDistance, 1e-9)
        assertEquals(0.0, car(0.0).displayDistance, 1e-9)
        assertEquals(Distance.UNIT_MILES_P1, car(1001 / 3.28084).displayUnit)
    }

    @Test fun `metric keeps its steps under 1 km, then kilometers keep the tenth`() {
        assertEquals(Distance.UNIT_METERS, car(437.0, imperial = false).displayUnit)
        assertEquals(450.0, car(437.0, imperial = false).displayDistance, 1e-9)
        assertEquals(Distance.UNIT_KILOMETERS_P1, car(1460.0, imperial = false).displayUnit)
        assertEquals(1.5, car(1460.0, imperial = false).displayDistance, 1e-9)
    }

    @Test fun `a negative or unknown distance is the nearest, not a crash`() {
        assertEquals(0.0, car(-5.0).displayDistance, 1e-9)
        assertEquals(0.0, car(Double.NaN, imperial = false).displayDistance, 1e-9)
    }
}
