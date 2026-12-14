package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripRowsTest {
    @Test fun aStartAndADestinationAloneOfferNoRemove() {
        assertFalse(TripRows.canRemove(2))
        assertFalse(TripRows.canRemove(1))
        assertEquals(listOf("me", "end"), TripRows.removeAt(listOf("me", "end"), 1))
    }

    @Test fun everyRowOfATripWithStopsCanGo() {
        val trip = listOf("me", "a", "b", "end")
        assertTrue(TripRows.canRemove(trip.size))
        assertEquals(listOf("a", "b", "end"), TripRows.removeAt(trip, 0))
        assertEquals(listOf("me", "b", "end"), TripRows.removeAt(trip, 1))
        assertEquals(listOf("me", "a", "b"), TripRows.removeAt(trip, 3))
    }

    @Test fun removingDownToTwoPointsThenStops() {
        val left = TripRows.removeAt(listOf("me", "a", "end"), 1)
        assertEquals(listOf("me", "end"), left)
        assertFalse(TripRows.canRemove(left.size))
    }

    @Test fun anIndexOffTheListChangesNothing() {
        val trip = listOf("me", "a", "end")
        assertEquals(trip, TripRows.removeAt(trip, 3))
        assertEquals(trip, TripRows.removeAt(trip, -1))
    }

    @Test fun theSameRowTwiceIsRemovedOnlyAtItsIndex() {
        // A round trip lists "your location" first and last.
        assertEquals(listOf("me", "a"), TripRows.removeAt(listOf("me", "a", "me"), 2))
    }
}
