package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapHiddenTest {
    @Test
    fun anyOneCoverHidesTheMap() {
        assertFalse(MapHidden.of(glance = false, page = false, wholeCovers = 0))
        assertTrue(MapHidden.of(glance = true, page = false, wholeCovers = 0))
        assertTrue(MapHidden.of(glance = false, page = true, wholeCovers = 0))
        assertTrue(MapHidden.of(glance = false, page = false, wholeCovers = 1))
        assertTrue(MapHidden.of(glance = false, page = false, wholeCovers = 2))
    }

    @Test
    fun onlyAHotDriveTakesTheHeatCap() {
        assertEquals(HeatCap.HOT_NAV_MAX_FPS, HeatCap.fps(drive = true, hot = true))
        assertEquals(HeatCap.UNCAPPED, HeatCap.fps(drive = false, hot = true))
        assertEquals(HeatCap.UNCAPPED, HeatCap.fps(drive = true, hot = false))
        assertEquals(HeatCap.UNCAPPED, HeatCap.fps(drive = false, hot = false))
    }

    @Test
    fun aMoveUnderAHiddenMapDoesNotHoldTheFollowAtTheFrameRate() {
        assertTrue(MapHidden.keepsFrameRate(moved = true, hidden = false))
        assertFalse(MapHidden.keepsFrameRate(moved = true, hidden = true))
        assertFalse(MapHidden.keepsFrameRate(moved = false, hidden = false))
        assertFalse(MapHidden.keepsFrameRate(moved = false, hidden = true))
    }
}
