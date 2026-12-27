package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class RouteBaseColorTest {
    @Test fun aDriveIsVioletByDayAndCyanAtNight() {
        assertEquals("#3B0DD9", routeTrafficColor(dark = false, navigating = true))
        assertEquals("#02CAE4", routeTrafficColor(dark = true, navigating = true))
    }

    @Test fun thePreviewHasItsOwnPair() {
        assertEquals("#4710FB", routeTrafficColor(dark = false, navigating = false))
        assertEquals("#01E8FF", routeTrafficColor(dark = true, navigating = false))
    }
}
