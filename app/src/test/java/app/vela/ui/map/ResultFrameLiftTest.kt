package app.vela.ui.map

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where a search's camera puts the view's old middle. */
class ResultFrameLiftTest {
    @After fun reset() { ResultFrame.browseSearch = false }

    @Test fun aBrowseSearchLeavesRoomForThePins() {
        ResultFrame.browseSearch = true
        assertEquals(49f, ResultFrame.lift(1604f, 0.0), 0.2f)
        assertEquals(98f, ResultFrame.lift(1604f, -1.0), 0.4f) // measured before the map zooms out by one
        assertEquals(240, ResultFrame.moveMs())
    }

    @Test fun searchThisAreaAndADriveStayAsTheyWere() {
        assertEquals(0f, ResultFrame.lift(1604f, 0.0), 0f)
        assertEquals(700, ResultFrame.moveMs())
    }
}
