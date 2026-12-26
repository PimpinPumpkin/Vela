package app.vela.ui.place

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MenuTabVisibleTest {
    @Test fun shownWhenTextMenuOrMenuPhotosPresent() {
        assertTrue(menuTabVisible(hasTextMenu = true, hasMenuPhotos = false, pillAsked = false, walkInFlight = false))
        assertTrue(menuTabVisible(hasTextMenu = false, hasMenuPhotos = true, pillAsked = false, walkInFlight = false))
        assertTrue(menuTabVisible(hasTextMenu = true, hasMenuPhotos = true, pillAsked = false, walkInFlight = false))
    }

    @Test fun hiddenWithoutMenuDataEvenWhileBackgroundWalkRuns() {
        assertFalse(menuTabVisible(hasTextMenu = false, hasMenuPhotos = false, pillAsked = false, walkInFlight = false))
        assertFalse(menuTabVisible(hasTextMenu = false, hasMenuPhotos = false, pillAsked = false, walkInFlight = true))
    }

    @Test fun keptAliveForMenuPillOnlyWhileWalkInFlight() {
        assertTrue(menuTabVisible(hasTextMenu = false, hasMenuPhotos = false, pillAsked = true, walkInFlight = true))
        assertFalse(menuTabVisible(hasTextMenu = false, hasMenuPhotos = false, pillAsked = true, walkInFlight = false))
    }
}
