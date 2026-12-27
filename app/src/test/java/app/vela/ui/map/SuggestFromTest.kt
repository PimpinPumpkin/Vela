package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The point the suggestions look around ([SuggestFrom]): the user in Davis, the map elsewhere. */
class SuggestFromTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5718, -121.4795) // 23 km from Davis
    private val sf = LatLng(37.7749, -122.4194) // over 100 km

    private fun window(view: LatLng?, spanM: Double? = 6_000.0, you: LatLng? = davis, inView: Boolean = false, byHand: Boolean = false, on: Boolean = true) =
        SuggestFrom.window(view, spanM, you, inView, byHand, on)

    @Test fun `a view left over a town nearby looks around the user`() {
        assertEquals(SuggestFrom.Window(davis, SuggestFrom.AROUND_YOU_M), window(sacramento))
        // Whatever the view's own height, which is of somewhere else.
        assertEquals(SuggestFrom.Window(davis, SuggestFrom.AROUND_YOU_M), window(sacramento, spanM = 60_000.0))
        assertEquals(SuggestFrom.Window(davis, SuggestFrom.AROUND_YOU_M), window(sacramento, spanM = 1_500.0))
    }

    @Test fun `a view with the user in it keeps its height around them, up to a town's`() {
        assertEquals(SuggestFrom.Window(davis, 1_500.0), window(LatLng(38.55, -121.75), spanM = 1_500.0, inView = true))
        assertEquals(SuggestFrom.Window(davis, 1_500.0), window(LatLng(38.55, -121.75), spanM = 1_500.0, inView = true, byHand = true))
        // Zoomed out to a region, the nearest branch is still the one meant.
        assertEquals(SuggestFrom.Window(davis, SuggestFrom.AROUND_YOU_M), window(LatLng(38.55, -121.75), spanM = 100_000.0, inView = true))
    }

    @Test fun `a view the user dragged to, another city, no fix or the dial off keep the view`() {
        assertEquals(SuggestFrom.Window(sacramento, 6_000.0), window(sacramento, byHand = true))
        assertEquals(SuggestFrom.Window(sf, 6_000.0), window(sf))
        assertEquals(SuggestFrom.Window(sacramento, 6_000.0), window(sacramento, you = null))
        assertEquals(SuggestFrom.Window(sacramento, 6_000.0), window(sacramento, on = false))
        assertEquals(SuggestFrom.Window(davis, SuggestFrom.AROUND_YOU_M), window(null, spanM = null))
    }

    @Test fun `a drag counts while the map stays where it ended, for a while`() {
        val min = 60_000L
        fun byHand(view: LatLng?, to: LatLng?, ago: Long) = SuggestFrom.byHand(view, 6_000.0, to, ago, 10 * min)
        assertTrue(byHand(sacramento, sacramento, min))
        assertTrue(byHand(sacramento, LatLng(38.5818, -121.4795), min)) // 1.1 km: a place opened in the view
        assertFalse(byHand(sacramento, davis, min)) // the app moved the map since
        assertFalse(byHand(sacramento, sacramento, 11 * min))
        assertFalse(byHand(sacramento, null, min))
        assertFalse(byHand(null, sacramento, min))
    }
}
