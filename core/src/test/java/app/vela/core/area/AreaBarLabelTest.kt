package app.vela.core.area

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The search bar's text once a place is open, and which kinds keep the quick-category chips over the map. */
class AreaBarLabelTest {
    private fun place(name: String, address: String? = null, type: String? = null) =
        Place(id = "g:$name", name = name, location = LatLng(60.17, 24.94), address = address, areaType = type)

    @Test fun chipsStayForACityAndANeighborhoodOnly() {
        assertTrue(AreaText.keepsMapChips(place("Helsinki"), AreaKind.CITY))
        assertTrue(AreaText.keepsMapChips(place("Capitol Hill"), AreaKind.NEIGHBORHOOD))
        assertFalse(AreaText.keepsMapChips(place("Malta"), AreaKind.COUNTRY))
        assertFalse(AreaText.keepsMapChips(place("Uusimaa"), AreaKind.REGION))
        assertFalse(AreaText.keepsMapChips(place("Repsol"), AreaKind.OTHER))
    }

}
