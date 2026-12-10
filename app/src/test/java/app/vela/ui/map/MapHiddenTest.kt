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
    fun aHiddenMapIsCappedHardestEvenOnAHotDrive() {
        assertEquals(HeatCap.HIDDEN_MAX_FPS, HeatCap.fps(hidden = true, drive = true, hot = true))
        assertEquals(HeatCap.HIDDEN_MAX_FPS, HeatCap.fps(hidden = true, drive = false, hot = false))
        assertEquals(1, HeatCap.HIDDEN_MAX_FPS)
    }

    @Test
    fun onlyAHotDriveTakesTheHeatCap() {
        assertEquals(HeatCap.HOT_NAV_MAX_FPS, HeatCap.fps(hidden = false, drive = true, hot = true))
        assertEquals(HeatCap.UNCAPPED, HeatCap.fps(hidden = false, drive = false, hot = true))
        assertEquals(HeatCap.UNCAPPED, HeatCap.fps(hidden = false, drive = true, hot = false))
        assertEquals(HeatCap.UNCAPPED, HeatCap.fps(hidden = false, drive = false, hot = false))
    }
}
