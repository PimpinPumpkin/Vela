package app.vela.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The OpenStreetMap town lookup belongs to the open weather sheet, never to a chip refresh. */
class MapWeatherTownNameTest {
    @Test fun aClosedSheetNeverAsks() {
        assertFalse(MapWeather.wantsTownName(title = null, sheetShown = false))
    }

    @Test fun anOpenSheetAsksOnlyWithoutAName() {
        assertTrue(MapWeather.wantsTownName(title = null, sheetShown = true))
        assertFalse(MapWeather.wantsTownName(title = "Davis", sheetShown = true))
    }
}
