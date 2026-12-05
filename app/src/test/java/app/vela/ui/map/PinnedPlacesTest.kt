package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Test

/** The map's result pins and the pin tap read one list, so with a results filter on, a tapped pin
 *  opens its own place, not the one at its index in the unfiltered results. Davis fixture. */
class PinnedPlacesTest {
    private fun p(id: String) = Place(id = id, name = id, location = LatLng(38.545, -121.74))
    private val state = MapUiState(results = listOf(p("a"), p("b"), p("c"), p("d")))

    @Test fun `with no filter every result has a pin, in order`() {
        assertEquals(listOf("a", "b", "c", "d"), pinnedPlaces(state, null).map { it.id })
    }

    @Test fun `a filter drops the same places from the pins as from the list`() {
        val pins = pinnedPlaces(state, setOf("b", "d"))
        assertEquals(listOf("b", "d"), pins.map { it.id })
        // The second pin on the map is "d"; its tap must open "d", not the unfiltered list's "b".
        assertEquals("d", pins.getOrNull(1)?.id)
    }
}
