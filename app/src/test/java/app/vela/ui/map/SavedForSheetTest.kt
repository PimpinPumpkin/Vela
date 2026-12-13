package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The open place's star holds when the tap resolves after it was put on: the sheet then shows
 *  Google's id, and the star is under the map label's id (SPEC 5.7). Davis fixture. */
class SavedForSheetTest {
    private val at = LatLng(38.5449, -121.7405)
    private val label = SavedPlace("lbl:davis-food-co-op", "Davis Food Co-op", at.lat, at.lng, bare = true)
    private val listing = Place(id = "g:co-op", name = "Davis Food Co-op", location = at)

    @Test fun `a star under the label's id holds once the sheet shows the listing`() {
        val s = MapUiState(selected = listing, sheetAlias = listing.id to label.id, saved = listOf(label))
        assertEquals(label, s.savedForSheet())
    }

    @Test fun `a star under the place's own id is found`() {
        val own = SavedPlace(listing.id, listing.name, at.lat, at.lng)
        assertEquals(own, MapUiState(selected = listing, saved = listOf(own)).savedForSheet())
    }

    @Test fun `an alias for another place does not count`() {
        val s = MapUiState(selected = listing, sheetAlias = "g:other" to label.id, saved = listOf(label))
        assertNull(s.savedForSheet())
    }

    @Test fun `nothing open, nothing saved`() {
        assertNull(MapUiState(saved = listOf(label)).savedForSheet())
    }
}
