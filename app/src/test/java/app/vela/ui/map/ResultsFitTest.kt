package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Test

/** Issue #1030: a search frames the results near the area searched, not a far city's branches. */
class ResultsFitTest {
    private val davisCenter = LatLng(38.5449, -121.7405)
    private val davis = LatLng(38.5450, -121.7600)
    private val sacDowntown = LatLng(38.5816, -121.4944)
    private val sacEast = LatLng(38.5650, -121.4500)
    private val natomas = LatLng(38.6450, -121.5250)
    private val elkGrove = LatLng(38.4088, -121.3716)
    private val sf = listOf(LatLng(37.7749, -122.4194), LatLng(37.7849, -122.4094), LatLng(37.7600, -122.4350), LatLng(37.7950, -122.4000))
    private val dc = listOf(LatLng(38.9072, -77.0369), LatLng(38.8951, -77.0364), LatLng(38.9200, -77.0300))
    private val louisville = listOf(LatLng(38.2527, -85.7585), LatLng(38.2200, -85.7000))

    /** A view [heightKm] tall and half as wide around [lat], [lng], as south, west, north, east. */
    private fun view(lat: Double, lng: Double, heightKm: Double): DoubleArray {
        val dLat = heightKm / 2 / 111.0
        val dLng = heightKm / 4 / (111.0 * Math.cos(Math.toRadians(lat)))
        return doubleArrayOf(lat - dLat, lng - dLng, lat + dLat, lng + dLng)
    }

    private fun fit(pts: List<LatLng>, me: LatLng?, v: DoubleArray) = ResultsFit.search(pts, me, v[0], v[1], v[2], v[3])

    private val davisView = view(38.5449, -121.7405, 6.4) // about zoom 13 on a phone

    @Test fun `a chain with branches in Davis and Sacramento searched from Davis frames those, not SF or DC`() {
        val pts = listOf(davis, sacDowntown, sacEast, natomas, elkGrove) + sf + dc.take(2)
        assertEquals(listOf(davis, sacDowntown, sacEast, natomas, elkGrove), fit(pts, davisCenter, davisView))
    }

    @Test fun `one near branch and one far one frame the near one`() {
        assertEquals(listOf(davis), fit(listOf(davis, sf[0]), davisCenter, davisView))
    }

    @Test fun `far branches outnumbering the near one still frame the near one`() {
        assertEquals(listOf(davis), fit(listOf(davis) + sf + dc, davisCenter, davisView))
    }

    @Test fun `a city searched from Davis frames that city whole and leaves a stray out`() {
        assertEquals(sf, fit(sf + dc.first(), davisCenter, davisView))
    }

    @Test fun `with nothing near, the nearest place and the results around it are framed`() {
        // Louisville is nearer Davis than DC is.
        assertEquals(louisville, fit(dc + louisville, davisCenter, davisView))
    }

    @Test fun `a view searched away from the user is anchored on the view`() {
        val sfView = view(37.7749, -122.4194, 6.4)
        assertEquals(sf.take(3), fit(listOf(davis) + sf.take(3), davisCenter, sfView))
    }

    @Test fun `without a fix the view's center is the anchor`() {
        assertEquals(listOf(davis, sacDowntown), fit(listOf(davis, sacDowntown, sf[0]), null, davisView))
    }

    @Test fun `a wide view frames everything inside it`() {
        val norCal = view(38.5449, -121.7405, 300.0)
        assertEquals(listOf(davis, sacDowntown) + sf.take(2), fit(listOf(davis, sacDowntown) + sf.take(2) + dc.first(), davisCenter, norCal))
    }

    @Test fun `a single result is framed alone`() {
        assertEquals(listOf(sf[0]), fit(listOf(sf[0]), davisCenter, davisView))
    }

    @Test fun `a list is framed by its middle and leaves a far place out`() {
        assertEquals(sf, ResultsFit.list(listOf(davis) + sf))
    }
}
