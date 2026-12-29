package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

class DriveRouteNoteTest {
    @Test fun noLiveTimeSaysNothingAboutTraffic() {
        assertEquals(DriveTraffic.UNKNOWN, driveTraffic(false, null))
    }

    @Test fun usualUntilClearlySlower() {
        assertEquals(DriveTraffic.USUAL, driveTraffic(true, null))
        assertEquals(DriveTraffic.USUAL, driveTraffic(true, 0.9))
        assertEquals(DriveTraffic.USUAL, driveTraffic(true, 1.15))
        assertEquals(DriveTraffic.SLOW, driveTraffic(true, 1.16))
    }
}
