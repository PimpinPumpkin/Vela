package app.vela.ui.place

import app.vela.core.data.PlaceParts
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TripPartsTest {
    private fun place(name: String, fid: String?, lat: Double) = Place(id = name, name = name, location = LatLng(lat, -121.59), featureId = fid)
    private val airport = place("Sacramento International Airport", "0x1:0x1", 38.695)
    private val a = place("Terminal A", "0x1:0xa", 38.693)
    private val b = place("Terminal B", "0x1:0xb", 38.697)
    private val found = PlaceParts.Found(airport.location, listOf(a, b))
    private val row = TripParts.View(airport, found.parts)

    @Test fun `the list goes with its own place`() {
        assertEquals(row, TripParts.next(null, airport, found))
        assertNull(TripParts.next(null, place("Arden Fair", "0x2:0x2", 38.6), found))
        assertNull(TripParts.next(null, airport, null))
    }

    @Test fun `a picked part keeps the row, and a tap on it goes back`() {
        val picked = TripParts.next(row, row.tapped(b), found)!!
        assertEquals("0x1:0xb", picked.picked)
        assertEquals(airport, picked.whole)
        assertEquals(airport, picked.tapped(b))
        assertEquals("Terminal A", picked.tapped(a).name)
        assertNull(TripParts.next(picked, airport, found)!!.picked)
    }

    @Test fun `another destination drops the row`() {
        assertNull(TripParts.next(row, place("Arden Fair", "0x2:0x2", 38.6), found))
        assertNull(TripParts.next(row, place("A point on the map", null, 38.6), found))
    }
}
