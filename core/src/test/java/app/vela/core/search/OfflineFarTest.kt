package app.vela.core.search

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Test

/** Offline search leaves out loose matches from far-away downloaded regions (SPEC 5.6). */
class OfflineFarTest {
    private val munich = LatLng(48.137, 11.575)
    private val delaware = LatLng(39.158, -75.524)

    @Test fun `a loose match on another continent is left out`() {
        val far = Place(id = "a", name = "Hamburger Haven", location = delaware)
        assertEquals(emptyList<Place>(), OfflineFar.keep("hamburg", listOf(far), munich))
    }

    @Test fun `a far place named as typed is kept`() {
        val dover = Place(id = "b", name = "Dover", location = delaware)
        assertEquals(listOf(dover), OfflineFar.keep("dover", listOf(dover), munich))
    }

    @Test fun `near rows are kept, and with no position or the dial at 0 everything is`() {
        val near = Place(id = "c", name = "Hamburger Hof", location = LatLng(48.2, 11.6))
        val far = Place(id = "d", name = "Hamburger Haven", location = delaware)
        assertEquals(listOf(near), OfflineFar.keep("hamburg", listOf(near, far), munich))
        assertEquals(listOf(near, far), OfflineFar.keep("hamburg", listOf(near, far), null))
        assertEquals(listOf(near, far), OfflineFar.keep("hamburg", listOf(near, far), munich, maxKm = 0.0))
    }
}
