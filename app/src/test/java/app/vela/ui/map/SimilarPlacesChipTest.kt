package app.vela.ui.map

import app.vela.R
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SimilarPlacesChipTest {
    private fun label(category: String?, placeType: String? = null) =
        similarChipLabel(Place("p", "A place", LatLng(38.5449, -121.7405), category = category, placeType = placeType))

    @Test fun theWordsGoByTheKindOfPlace() {
        assertEquals(R.string.place_see_nearby_coffee, label("Coffee shop"))
        assertEquals(R.string.place_see_nearby_coffee, label("Caf\u00e9"))
        assertEquals(R.string.place_see_nearby_hotels, label("3-star hotel"))
        assertEquals(R.string.place_see_similar, label("Mexican restaurant"))
    }

    @Test fun anAreaASightAndAPinHaveNone() {
        assertNull(label(null))
        assertNull(label("City in California"))
        assertNull(label("Country"))
        assertNull(label("Area", "locality"))
        assertNull(label("Tourist attraction"))
        assertEquals(R.string.place_see_similar, label("City park"))
    }
}
