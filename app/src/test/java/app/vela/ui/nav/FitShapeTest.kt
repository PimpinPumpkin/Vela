package app.vela.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class FitShapeTest {
    @Test fun `a tick of the figures keeps the fit`() {
        assertEquals(fitShape("15.3 mi · 20:45"), fitShape("15.2 mi · 20:46"))
        assertEquals(fitShape("24 min"), fitShape("23 min"))
    }

    @Test fun `another unit, word or count of digits starts it over`() {
        assertNotEquals(fitShape("15.3 mi · 20:45"), fitShape("900 ft · 20:45"))
        assertNotEquals(fitShape("15.3 mi · 20:45"), fitShape("15.3 mi · 20:45 · Paused"))
        assertNotEquals(fitShape("10 min"), fitShape("9 min"))
    }
}
