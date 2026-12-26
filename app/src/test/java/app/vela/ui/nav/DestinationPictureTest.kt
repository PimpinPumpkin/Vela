package app.vela.ui.nav

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DestinationPictureTest {
    private val line = listOf(LatLng(38.5450, -121.7400), LatLng(38.5450, -121.7380))

    @Test fun thePictureLooksAtAPlaceBesideTheEndOfTheRoute() {
        assertEquals(0.0, arrivalFacing(line, LatLng(38.5453, -121.7380)), 1.0) // the place is north of the end
    }

    @Test fun elseItLooksTheWayTheRouteArrives() {
        assertEquals(90.0, arrivalFacing(line, null), 1.0)
        assertEquals("a place far off the end is not what the end looks at", 90.0, arrivalFacing(line, LatLng(38.5600, -121.7380)), 1.0)
        assertEquals(0.0, arrivalFacing(listOf(line[0]), null), 0.0)
    }

    @Test fun theDotStandsLowerTheNearerThePlaceIs() {
        assertTrue(destDotY(10.0) > destDotY(40.0))
        assertTrue(destDotY(1.0) <= 0.9 && destDotY(1000.0) >= 0.5)
    }
}
