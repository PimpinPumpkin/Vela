package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

class RouteDetailHeaderTest {
    @Test fun dropsTheLineNameThePillShows() {
        assertEquals("High Barnet", routeDetailHeader("Northern · High Barnet", "High Barnet", "Northern"))
    }

    @Test fun keepsTheTitleWhileThePillIsNotShown() {
        assertEquals("Northern · High Barnet", routeDetailHeader("Northern · High Barnet", null, null))
    }

    @Test fun keepsATitleThatStartsWithAnotherName() {
        assertEquals("N · High Barnet", routeDetailHeader("N · High Barnet", "High Barnet", "Northern"))
    }

    @Test fun aTitleThatIsOnlyTheLineNameShowsTheHeadsign() {
        assertEquals("High Barnet", routeDetailHeader("Northern", "High Barnet", "Northern"))
        assertEquals("Northern", routeDetailHeader("Northern", null, "Northern"))
    }

    @Test fun noTitleFallsBackToHeadsignThenLine() {
        assertEquals("High Barnet", routeDetailHeader(null, "High Barnet", "Northern"))
        assertEquals("Northern", routeDetailHeader(null, null, "Northern"))
    }
}
