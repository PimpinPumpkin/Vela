package app.vela.ui.map

import app.vela.ui.TransitLayer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The search page's Transit cell shows the lines only while its "Transit stations" search is open, and never
 *  touches the stored layer setting. */
class SearchTransitCellTest {
    @Before @After fun reset() {
        TransitLayer.on.value = false
        TransitLayer.searchArmed.value = false
    }

    @Test fun linesAreOffForTheStationsSearchUntilTheCellArmsIt() {
        assertFalse(TransitLayer.linesWanted(TransitLayer.STATIONS_QUERY))
        TransitLayer.searchArmed.value = true
        assertTrue(TransitLayer.linesWanted(TransitLayer.STATIONS_QUERY))
    }

    @Test fun anotherQueryOrAClosedSearchDropsThemAgain() {
        TransitLayer.searchArmed.value = true
        assertFalse(TransitLayer.linesWanted("Coffee"))
        assertFalse(TransitLayer.linesWanted(""))
    }

    @Test fun theStoredSettingIsNeverWrittenByTheSearch() {
        TransitLayer.searchArmed.value = true
        TransitLayer.linesWanted(TransitLayer.STATIONS_QUERY)
        assertFalse(TransitLayer.on.value)
        // The user's own choice still shows them for any query.
        TransitLayer.searchArmed.value = false
        TransitLayer.on.value = true
        assertTrue(TransitLayer.linesWanted("Coffee"))
        assertEquals("Transit stations", TransitLayer.STATIONS_QUERY)
    }
}
