package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

/** The summary and the list of routes give a route's time the same words ([routeTimeWord]). */
class RouteTimeWordTest {
    @Test fun `under a minute slower is about the same time`() {
        assertEquals(RouteTimeWord.SAME, routeTimeWord(false, 640.0, 600.0))
        assertEquals(RouteTimeWord.SAME, routeTimeWord(false, 659.0, 600.0))
        assertEquals(RouteTimeWord.SAME, routeTimeWord(false, 600.0, 600.0))
    }

    @Test fun `a minute or more slower is slower`() {
        assertEquals(RouteTimeWord.SLOWER, routeTimeWord(false, 660.0, 600.0))
        assertEquals(RouteTimeWord.SLOWER, routeTimeWord(false, 900.0, 600.0))
    }

    @Test fun `the fastest route is the fastest`() {
        assertEquals(RouteTimeWord.FASTEST, routeTimeWord(true, 600.0, 600.0))
    }
}
