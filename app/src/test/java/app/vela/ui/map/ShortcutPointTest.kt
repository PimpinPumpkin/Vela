package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SavedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortcutPointTest {
    private val home = SavedPlace("s1", "620 G St", 38.5449, -121.7405, "Davis, CA")
    private fun hit(name: String, lat: Double, lng: Double = -121.7405) = Place(id = "h$lat", name = name, location = LatLng(lat, lng))

    @Test fun theHouseItselfIsTaken() {
        assertEquals(38.5462, ShortcutPoint.exact(listOf(hit("620 G St", 38.5462), hit("Davis Food Co-op", 38.5450)), home)!!.location.lat, 1e-9)
    }

    @Test fun theSamePointIsLeftAlone() {
        assertNull(ShortcutPoint.exact(listOf(hit("620 G St", 38.5449)), home))
    }

    @Test fun anotherTownsStreetIsNotTaken() {
        assertNull(ShortcutPoint.exact(listOf(hit("620 G St", 38.5800)), home))
        assertNull(ShortcutPoint.exact(emptyList(), home))
    }
}
