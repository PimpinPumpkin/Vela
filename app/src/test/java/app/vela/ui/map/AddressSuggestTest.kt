package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The autocomplete's address rows (AddressSuggest). Davis fixture, the view over downtown: the
 * autocomplete answers a Davis house typed with its town with houses of that number in another
 * state's town of a similar name, and the search endpoint finds the house in Davis.
 */
class AddressSuggestTest {
    private val view = LatLng(38.5449, -121.7405)
    private val term = "1451 W Covell Blvd Davis"
    private val nearM = MapViewModel.SUGGEST_NEAR_M

    private fun place(id: String, name: String, address: String, at: LatLng) = Place(id = id, name = name, location = at, address = address)

    private val elsewhere = listOf(
        place("g:1", "1451 West Coville Road", "St David, AZ", LatLng(31.92, -110.25)),
        place("g:2", "1451 Covey Lane", "St David, AZ", LatLng(31.91, -110.23)),
    )
    private val house = place("s:1", "1451 W Covell Blvd", "1451 W Covell Blvd, Davis, CA 95616", LatLng(38.5575, -121.7633))

    @Test fun `rows that are not the address near the view leave it missing`() {
        assertTrue(AddressSuggest.missing(term, view, elsewhere, nearM))
        // The same house in another state does not count either.
        val far = house.copy(location = LatLng(31.92, -110.25))
        assertTrue(AddressSuggest.missing(term, view, elsewhere + far, nearM))
    }

    @Test fun `a row that is the address near the view answers it`() {
        assertFalse(AddressSuggest.missing(term, view, elsewhere + house, nearM))
    }

    @Test fun `a name or a view-less query is never an address to look for`() {
        assertFalse(AddressSuggest.missing("Elm Street Cafe", view, elsewhere, nearM))
        assertFalse(AddressSuggest.missing(term, null, elsewhere, nearM))
    }

    @Test fun `the search's rows that are the address near the view lead, the whole street first`() {
        val east = place("s:2", "1451 E Covell Blvd", "1451 E Covell Blvd, Davis, CA 95618", LatLng(38.5610, -121.7290))
        val shop = place("s:3", "Covell Hardware", "1450 W Covell Blvd, Davis, CA 95616", LatLng(38.5576, -121.7632))
        val found = listOf(shop, east, house) + elsewhere
        assertEquals(listOf(house, east), AddressSuggest.hits(term, view, found, nearM))
        assertEquals(emptyList<Place>(), AddressSuggest.hits(term, view, elsewhere, nearM))
    }
}
