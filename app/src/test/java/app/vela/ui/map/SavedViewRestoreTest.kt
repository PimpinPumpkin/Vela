package app.vela.ui.map

import androidx.lifecycle.SavedStateHandle
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Process death: what is saved from the state, how it reads back, and when it is restored. */
class SavedViewRestoreTest {
    private val davis = Place(id = "p1", name = "Davis Food Co-op", location = LatLng(38.5449, -121.7405), featureId = "0x1:0x2", address = "620 G St")

    @Test fun openPlaceIsKeptAsItsReference() {
        val v = SavedView.of(MapUiState(selected = davis))
        assertEquals(SavedView.PlaceRef("p1", "Davis Food Co-op", 38.5449, -121.7405, "0x1:0x2", "620 G St"), v.place)
        assertNull(v.query)
    }

    @Test fun roundTripThroughTheHandle() {
        val h = SavedStateHandle()
        SavedView.write(h, SavedView.of(MapUiState(selected = davis)))
        val back = SavedView.read(h)
        assertEquals("p1", back.place?.id)
        assertEquals(davis.location, back.place?.toPlace()?.location)
        assertEquals("0x1:0x2", back.place?.toPlace()?.featureId)
    }

    @Test fun searchListIsKeptAsItsQuery() {
        val v = SavedView.of(MapUiState(query = " coffee ", results = listOf(davis)))
        assertNull(v.place)
        assertEquals("coffee", v.query)
        val h = SavedStateHandle()
        SavedView.write(h, v)
        assertEquals("coffee", SavedView.read(h).query)
    }

    @Test fun placeOpenedFromTheListRestoresAsThePlace() {
        val v = SavedView.of(MapUiState(query = "coffee", results = listOf(davis), selected = davis))
        assertEquals("p1", v.place?.id)
        assertNull(v.query)
    }

    @Test fun aCityComesBackAsACity() {
        val city = Place(id = "c1", name = "Sacramento", location = LatLng(38.5816, -121.4944), featureId = "0x3:0x4", placeType = "locality", category = "City in California")
        val h = SavedStateHandle()
        SavedView.write(h, SavedView.of(MapUiState(selected = city)))
        val back = SavedView.read(h).place!!.toPlace()
        assertEquals("locality", back.placeType)
        assertEquals("City in California", back.category)
    }

    @Test fun nothingOpenIsNothingSaved() {
        val h = SavedStateHandle()
        SavedView.write(h, SavedView.of(MapUiState(selected = davis)))
        SavedView.write(h, SavedView.of(MapUiState()))
        val back = SavedView.read(h)
        assertNull(back.place)
        assertNull(back.query)
    }

    @Test fun driveReplayAndOwnPlacesAreNotSaved() {
        assertNull(SavedView.of(MapUiState(selected = davis, navigating = true)).place)
        assertNull(SavedView.of(MapUiState(selected = davis, replaying = true)).place)
        assertNull(SavedView.of(MapUiState(selected = davis.copy(id = "parking:1"))).place)
        assertNull(SavedView.of(MapUiState(selected = davis.copy(id = "me"))).place)
    }

    @Test fun aRealPlaceWhoseIdStartsWithMeIsKeptAndAFilteredPlaceHidesTheList() {
        assertEquals("meadow:1", SavedView.of(MapUiState(selected = davis.copy(id = "meadow:1"))).place?.id)
        val own = SavedView.of(MapUiState(query = "coffee", results = listOf(davis), selected = davis.copy(id = "me")))
        assertNull(own.place)
        assertNull(own.query)
        assertNull(SavedView.of(MapUiState(selected = davis, directionsOpen = true)).place)
        assertNull(SavedView.of(MapUiState(selected = davis.copy(location = LatLng(Double.POSITIVE_INFINITY, 0.0)))).place)
    }

    @Test fun pinReopensByItsPoint() {
        val pin = Place(id = "pin:38.5,-121.7", name = "Dropped pin", location = LatLng(38.5, -121.7))
        assertTrue(SavedView.of(MapUiState(selected = pin)).place!!.isPin)
        assertFalse(SavedView.of(MapUiState(selected = davis)).place!!.isPin)
    }

    @Test fun restoresOnlyOntoABareMap() {
        assertTrue(SavedView.canRestoreOnto(MapUiState()))
        assertFalse(SavedView.canRestoreOnto(MapUiState(selected = davis)))
        assertFalse(SavedView.canRestoreOnto(MapUiState(query = "x")))
        assertFalse(SavedView.canRestoreOnto(MapUiState(results = listOf(davis))))
        assertFalse(SavedView.canRestoreOnto(MapUiState(navigating = true)))
        assertFalse(SavedView.canRestoreOnto(MapUiState(searching = true)))
        assertFalse(SavedView.canRestoreOnto(MapUiState(pickingDest = true)))
    }
}
