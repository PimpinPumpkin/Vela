package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class RouteBaseColorTest {
    @Test fun violetByDayAndCyanAtNight() {
        assertEquals("#4710FB", routeTrafficColor(dark = false))
        assertEquals("#01E8FF", routeTrafficColor(dark = true))
    }

    @Test fun theTurnBubbleIsDeepBlueByDayAndCyanAtNight() {
        assertEquals(0xFF0420D2.toInt(), turnBubbleFill(dark = false))
        assertEquals(0xFF70DCFF.toInt(), turnBubbleFill(dark = true))
        assertEquals(0xFF013747.toInt(), turnBubbleInk(dark = true))
    }
}
