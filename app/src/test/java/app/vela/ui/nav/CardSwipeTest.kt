package app.vela.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardSwipeTest {
    @Test fun aLongDragChangesTheStepAndAShortOneDoesNot() {
        assertEquals(1, swipeStep(-SWIPE_PX, hasPrev = true, hasNext = true))
        assertEquals(-1, swipeStep(SWIPE_PX, hasPrev = true, hasNext = true))
        assertEquals(0, swipeStep(-SWIPE_PX + 1f, hasPrev = true, hasNext = true))
    }

    @Test fun thereIsNothingBeyondTheFirstAndTheLastStep() {
        assertEquals(0, swipeStep(-400f, hasPrev = true, hasNext = false))
        assertEquals(0, swipeStep(400f, hasPrev = false, hasNext = true))
    }

    @Test fun aRoadsCompassLetterAndStreetWordAreItsSmallWords() {
        assertEquals(Triple("E", "8th", "St"), roadNameParts("E 8th St"))
        assertEquals(Triple("N", "Broadway", null), roadNameParts("N Broadway"))
        assertEquals(Triple(null, "E", "St"), roadNameParts("E St"))
        assertEquals(Triple(null, "Russell", "Blvd"), roadNameParts("Russell Blvd"))
        assertEquals(Triple(null, "Sacramento", null), roadNameParts("Sacramento"))
    }

    @Test fun theArrivalNamesThePlaceOverItsStreet() {
        assertEquals("Farmers Market" to "301 C St", destinationLines("Farmers Market", "301 C St, Davis, CA 95616"))
        assertEquals("301 C St" to null, destinationLines("301 C St", "301 C St, Davis, CA 95616"))
        assertEquals("301 C Street" to null, destinationLines("", "301 C Street, Davis"))
        assertEquals("Farmers Market" to null, destinationLines("Farmers Market", ""))
        assertNull(destinationLines(null, " "))
    }
}
