package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import app.vela.core.data.footprint.AreaFitBounds
import app.vela.core.data.google.GoogleResponse
import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import app.vela.core.model.Place
import app.vela.core.search.OpenFarName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The box a search reply frames its place with ([Place.viewport]), on recorded replies, and what is made of it. */
class PlaceViewportTest {
    private val davis = LatLng(38.5449, -121.7405)
    private fun first(file: String, query: String): Place =
        SearchParser.parse(query, GoogleResponse.parse(javaClass.getResource("/area/$file.txt")!!.readText()), davis).places.first()

    @Test fun `a city's reply holds its box`() {
        for ((file, name) in listOf("city/search_San_Francisco" to "San Francisco", "cityfirst/search_London_davis" to "London")) {
            val p = first(file, name)
            val b = p.viewport
            assertNotNull(name, b)
            assertTrue("$name $b", p.location.lat in b!!.south..b.north && p.location.lng in b.west..b.east)
            assertTrue("$name $b", b.north - b.south in 0.05..1.0)
        }
    }

    @Test fun `a country's is a country's size`() {
        val b = first("cityfirst/search_Iceland_davis", "Iceland").viewport!!
        assertTrue("$b", b.south > 62.0 && b.north < 68.0 && b.west < -20.0 && b.east > -15.0)
    }

    @Test fun `framed whole, or at the lowest zoom around its point`() {
        val box = LatLngBounds(38.0, -122.0, 39.0, -121.0)
        val whole = OpenFarName.frameBox(box, davis, 0.0, 411.0, 891.0)!!
        assertEquals(-121.5, whole.center.lng, 1e-9)
        val near = OpenFarName.frameBox(box, davis, 9.5, 411.0, 891.0)!!
        assertTrue(whole.zoom < 9.5)
        assertEquals(9.5, near.zoom, 0.0)
        assertEquals(davis.lng, near.center.lng, 1e-9)
        assertNull(OpenFarName.frameBox(LatLngBounds(38.0, -122.0, 38.0, -121.0), davis, 0.0, 411.0, 891.0))
    }

    @Test fun `land that takes under half of the box is framed instead`() {
        val box = LatLngBounds(20.0, 116.0, 26.0, 123.0)
        assertTrue(AreaFitBounds.tighter(LatLngBounds(21.9, 120.0, 25.3, 122.0), box))
        assertFalse(AreaFitBounds.tighter(LatLngBounds(20.5, 116.5, 25.5, 122.5), box))
        assertFalse(AreaFitBounds.tighter(LatLngBounds(10.0, 120.0, 12.0, 121.0), box)) // not inside it
    }
}
