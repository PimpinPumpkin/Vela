package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The frame of a planned trip, and the rings to its door (SPEC 4.8c). */
class TripFrameTest {
    @Test fun `the trip has 20 dp on every side of the strip between card and sheet`() {
        // 720 x 1604 px at 1.75 px a dp, the card's lower edge at 253, the sheet's top at 830.
        val fp = fitPaddingBeside(720, 1604, 0, TripFrame.topPx(253, 1.75f), 1604 - 830, TripFrame.marginPx(1.75f), 100)
        assertEquals(listOf(35, 302, 35, 809), fp.toList())
        assertEquals(0, TripFrame.topPx(0, 1.75f))
    }

    @Test fun `a small screen still has a frame`() {
        val fp = fitPaddingBeside(240, 320, 0, TripFrame.topPx(90, 1f), 170, TripFrame.marginPx(1f), 60)
        assertTrue(fp[0] + fp[2] < 240 && fp[1] + fp[3] < 320)
    }

    @Test fun `the sheet frames the trip again only on its way to the bar and back`() {
        val f = SheetFrame()
        var ms = 0L
        fun at(inset: Int, trip: Int = 1): Int? { ms += 2_000; return f.insetFor(trip, inset, 1604, ms) }
        assertEquals(774, at(774))
        assertNull("full", at(1155))
        assertNull("back from full", at(774))
        assertEquals("the bar takes two fifths of the freed height", 774 - (774 - 273) * 2 / 5, at(273))
        assertNull(at(273))
        assertEquals("up again", 774, at(774))
        assertEquals("a row more in the sheet", 820, at(820))
        assertEquals("another trip", 273, at(273, trip = 2))
    }

    @Test fun `the same trip is framed again after it left the map`() {
        val f = SheetFrame()
        // Beside a side panel nothing covers the bottom, so the second asking looks like the first.
        assertEquals(0, f.insetFor(1, 0, 720, 0))
        assertNull(f.insetFor(1, 0, 720, 2_000))
        f.forget()
        assertEquals(0, f.insetFor(1, 0, 720, 4_000))
    }

    @Test fun `the measured sheet replaces the first guess as it is`() {
        val f = SheetFrame()
        assertEquals(930, f.insetFor(1, 930, 1604, 0))
        assertEquals(560, f.insetFor(1, 560, 1604, 300))
    }

    @Test fun `rings run from the end of the way to the place, not over a long gap`() {
        val route = listOf(LatLng(38.5449, -121.7405), LatLng(38.5460, -121.7405))
        val door = LatLng(38.5464, -121.7405) // 44 m on
        assertEquals(listOf(route.last(), door), RouteDoor.way(route, door))
        assertEquals(emptyList<LatLng>(), RouteDoor.way(route, null))
        assertEquals(emptyList<LatLng>(), RouteDoor.way(route, route.last()))
        assertEquals(emptyList<LatLng>(), RouteDoor.way(route, LatLng(38.5560, -121.7405)))
        assertEquals(emptyList<LatLng>(), RouteDoor.way(route.take(1), door))
    }

    @Test fun aDestinationAtTheTopOfTheTripGetsRoomForItsPin() {
        assertEquals(38, TripFrame.pinRoomPx(38.55, 38.55, 38.54, 2f))
        assertEquals(38, TripFrame.pinRoomPx(38.5485, 38.55, 38.54, 2f))
        assertEquals("the end is at the bottom", 0, TripFrame.pinRoomPx(38.54, 38.55, 38.54, 2f))
    }
}
