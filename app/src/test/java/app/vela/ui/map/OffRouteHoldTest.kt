package app.vela.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OffRouteHoldTest {
    @Test fun theMapKeepsItsHeadingForTenSecondsAfterAWrongTurn() {
        assertFalse("on the route", holdsHeading(0L, 5_000L))
        assertTrue(holdsHeading(5_000L, 5_000L))
        assertTrue(holdsHeading(5_000L, 14_900L))
        assertFalse("no new route came", holdsHeading(5_000L, 15_000L))
    }

    @Test fun aDriveDrawnFreeIsNotTurnedNorthUp() {
        assertFalse("navigating", levelsMap(navMode = true, freeDrawn = false))
        assertFalse("off the route or paused", levelsMap(navMode = false, freeDrawn = true))
        assertTrue("the drive is over", levelsMap(navMode = false, freeDrawn = false))
    }
}
