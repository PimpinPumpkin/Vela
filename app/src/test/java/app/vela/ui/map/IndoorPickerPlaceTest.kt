package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The floor pill keeps above the open sheet's top edge and hides when no room is left (SPEC 6.4a). */
class IndoorPickerPlaceTest {
    private val hostH = 2000
    private val pillH = 410
    private val minTop = 334
    private val gap = 28

    private fun top(sheetTop: Int) = indoorPickerTop(hostH, pillH, minTop, gap, sheetTop)

    @Test fun noSheetKeepsTheUsualSpot() {
        // 33.5% of the host minus half the pill.
        assertEquals(465, top(indoorSheetTop(hostH, null, null)))
    }

    @Test fun lowSheetLeavesItAlone() {
        assertEquals(465, top(1200))
    }

    @Test fun sheetRisingLiftsItAboveTheEdge() {
        // Sheet top 900: the bottom edge must sit 28 px above it.
        assertEquals(900 - gap - pillH, top(900))
    }

    @Test fun sheetNearTheTopLeavesNoRoom() {
        assertNull(top(80))
        // Exactly enough room still draws, one pixel less does not.
        assertEquals(minTop, top(minTop + pillH + gap))
        assertNull(top(minTop + pillH + gap - 1))
    }

    @Test fun theSheetOverTheMapDecides() {
        assertNull(top(indoorSheetTop(hostH, 0, null))) // up, not measured yet: nothing is drawn over it
        assertEquals(800 - gap - pillH, top(indoorSheetTop(hostH, 800, null)))
        assertEquals(800 - gap - pillH, top(indoorSheetTop(hostH, null, 800)))
        assertEquals(800, indoorSheetTop(hostH, 900, 800))
        assertEquals(465, top(indoorSheetTop(hostH, 1400, null)))
    }
}
