package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.weather.SeaConditions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A name-only beach shows the row only after the map's water data confirmed it (SeaHolder.byName); the old no-category contract still holds without it. */
class SeaNameBeachTest {
    private val reading = SeaConditions(25.0, null, null, null, null, null, null, 25.0, 55.0)
    private val place = Place(id = "jb", name = "Jumeirah Open Beach", location = LatLng(25.2, 55.2), category = "Wellness center")

    @Test fun rowNeedsTheShoreConfirmation() {
        SeaHolder.byName.remove("jb")
        assertNull(seaForSheet("jb" to reading, place))
        SeaHolder.byName.add("jb")
        try { assertEquals(reading, seaForSheet("jb" to reading, place)) } finally { SeaHolder.byName.remove("jb") }
    }
}
