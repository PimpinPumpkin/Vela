package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which pages get the large picture of the street (SPEC 10.7). */
class StreetStillTest {
    private fun place(id: String, category: String? = null, type: String? = null, photos: List<String> = emptyList(), rating: Double? = null) =
        Place(id = id, name = "x", location = LatLng(38.5449, -121.7405), category = category, placeType = type, photoUrls = photos, rating = rating)

    @Test fun `an address and a pin get it at once, a tapped place only once it is known to be one`() {
        assertTrue(StreetStills.wanted(place("pin:1"), resolving = true))
        assertTrue(StreetStills.wanted(place("g:1"), resolving = false))
        assertFalse(StreetStills.wanted(place("g:1"), resolving = true))
    }

    @Test fun `a stop gets it when it has no photos of its own`() {
        for (c in listOf("Bus stop", "Train station", "Light rail station", "Ferry terminal")) assertTrue(c, StreetStills.wanted(place("g:2", c), false))
        assertFalse(StreetStills.wanted(place("g:2", "Bus stop", photos = listOf("a")), false))
    }

    @Test fun `a business, an area, a parked car and a drawn shape get none`() {
        assertFalse(StreetStills.wanted(place("g:3", "Gas station"), false))
        assertFalse(StreetStills.wanted(place("g:3", "Coffee shop"), false))
        assertFalse(StreetStills.wanted(place("g:3", rating = 4.0), false))
        assertFalse(StreetStills.wanted(place("g:4", type = "locality"), false))
        assertFalse(StreetStills.wanted(place("parking:1"), false))
        assertFalse(StreetStills.wanted(place("shape:1"), false))
    }
}
