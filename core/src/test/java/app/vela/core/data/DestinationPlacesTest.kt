package app.vela.core.data

import app.vela.core.config.TuneOverride
import app.vela.core.model.LatLng
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a trip to a place ends: Google's end of its route, however far from the pin (the airport
 *  of Sacramento, its pin between the runways, its curb about a kilometer off). */
class DestinationPlacesTest {
    private val pin = LatLng(38.6955, -121.5910)
    private fun off(northM: Double) = LatLng(pin.lat + northM / 111_195.0, pin.lng)
    private val curb = off(-1_000.0)
    private val start = off(-20_000.0)
    private val line = listOf(start, off(-5_000.0), curb)

    @After fun reset() { DestinationPlaces.clear(); TuneOverride.reader = null }

    @Test fun `a place is reached at its curb, a bare point is not`() {
        assertFalse(DestinationPlaces.reaches(curb, line, pin, 500.0))
        assertEquals(pin, DestinationPlaces.routeEnd(line, pin))
        DestinationPlaces.remember(pin, "Airport", "0x1:0x2")
        assertTrue(DestinationPlaces.reaches(curb, line, pin, 500.0))
        assertEquals(curb, DestinationPlaces.routeEnd(line, pin))
        // Another route that ends at the curb, and one that stops short of both.
        assertTrue(DestinationPlaces.reaches(off(-1_200.0), line, pin, 500.0))
        assertFalse(DestinationPlaces.reaches(off(-3_000.0), line, pin, 500.0))
        assertFalse(DestinationPlaces.reaches(null, line, pin, 500.0))
    }

    @Test fun `a line that ends past the limit is cut short, not the place's end`() {
        DestinationPlaces.remember(pin, "Airport", "0x1:0x2")
        assertFalse(DestinationPlaces.isEnd(off(-6_000.0), pin))
        assertFalse(DestinationPlaces.reaches(off(-6_000.0), listOf(start, off(-6_000.0)), pin, 500.0))
    }

    @Test fun `the drive's end lasts as long as the drive`() {
        DestinationPlaces.driveEndsAt(pin, curb)
        assertNull("not asked for as a place", DestinationPlaces.driveEnd(pin))
        DestinationPlaces.remember(pin, "Airport", "0x1:0x2")
        DestinationPlaces.driveEndsAt(pin, curb)
        assertEquals(curb, DestinationPlaces.driveEnd(pin))
        assertNull(DestinationPlaces.driveEnd(start))
        DestinationPlaces.driveOver()
        assertNull(DestinationPlaces.driveEnd(pin))
    }

    @Test fun `the switch brings back the pin`() {
        DestinationPlaces.remember(pin, "Airport", "0x1:0x2")
        DestinationPlaces.driveEndsAt(pin, curb)
        TuneOverride.reader = { key -> if (key == "placeEnd") 0.0 else null }
        assertNull(DestinationPlaces.driveEnd(pin))
        assertFalse(DestinationPlaces.reaches(curb, line, pin, 500.0))
        assertEquals(pin, DestinationPlaces.routeEnd(line, pin))
        assertEquals("a store's door still counts", off(-300.0), DestinationPlaces.routeEnd(listOf(start, off(-300.0)), pin))
    }
}
