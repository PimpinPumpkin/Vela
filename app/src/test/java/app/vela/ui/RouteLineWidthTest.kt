package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteLineWidthTest {
    @Test
    fun `thin choice is present and returns half factor`() {
        assertTrue(RouteLineWidth.THIN in RouteLineWidth.CHOICES)
        assertEquals(0.5, RouteLineWidth.factorOf(RouteLineWidth.THIN), 0.0)
    }

    @Test
    fun `existing choices keep their factors`() {
        assertEquals(1.0, RouteLineWidth.factorOf(RouteLineWidth.NORMAL), 0.0)
        assertEquals(1.35, RouteLineWidth.factorOf(RouteLineWidth.THICK), 0.0)
        assertEquals(1.7, RouteLineWidth.factorOf(RouteLineWidth.EXTRA), 0.0)
        assertEquals(1.0, RouteLineWidth.factorOf("unknown"), 0.0)
    }
}
