package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripFitTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)
    private val ends = listOf(davis, sacramento)

    @Test fun `a trip is framed once, and again when the free strip changes`() {
        val fit = TripFit()
        assertTrue(fit.moves(ends, 0, 0, 900))
        assertFalse(fit.moves(ends, 0, 0, 900))
        assertFalse(fit.moves(ends.toList(), 0, 0, 900)) // the same ends in a new list
        assertTrue(fit.moves(ends, 0, 300, 900)) // the top card has been measured
    }

    @Test fun `the finished route does not move the map its early line framed`() {
        val fit = TripFit()
        val early = listOf(davis, LatLng(38.560, -121.62), sacramento)
        assertTrue(fit.moves(early, 0, 300, 900))
        val finished = listOf(LatLng(38.5448, -121.7404), LatLng(38.5601, -121.62), LatLng(38.5817, -121.4945))
        assertFalse(fit.moves(finished, 0, 300, 900))
    }

    @Test fun `stops beside the road stay in the overview when the results list folds`() {
        val fit = TripFit()
        val stops = TripFit.boxOf(listOf(LatLng(38.52, -121.63), LatLng(38.60, -121.56)))
        assertTrue(fit.moves(ends, 0, 0, 900))
        val midway = TripFit.boxOf(listOf(LatLng(38.56, -121.63)))
        assertTrue(fit.moves(ends, 0, 0, 900, midway)) // refit a panned trip on opening
        assertFalse(fit.moves(ends, 0, 0, 900, midway))
        assertTrue(fit.moves(ends, 0, 0, 900, stops))
        assertTrue(fit.moves(ends, 0, 0, 0, stops))
        assertEquals(stops.union(TripFit.boxOf(ends)), fit.framed)
        assertFalse(fit.moves(ends, 0, 0, 0, stops))
    }

    @Test fun `a line that leaves the framed box or needs far less of it is framed again`() {
        val fit = TripFit()
        assertTrue(fit.moves(ends, 0, 300, 900))
        assertTrue(fit.moves(ends + LatLng(38.95, -121.60), 0, 300, 900))
        assertTrue(fit.moves(ends, 0, 300, 900))
        assertTrue(fit.moves(listOf(davis, LatLng(38.56, -121.60)), 0, 300, 900))
    }

    @Test fun `the next trip is framed even when it is the same one`() {
        val fit = TripFit()
        assertTrue(fit.moves(ends, 0, 300, 900))
        fit.reset()
        assertTrue(fit.moves(ends, 0, 300, 900))
    }

    @Test fun `one point is not a trip`() {
        assertFalse(TripFit().moves(listOf(davis), 0, 0, 0))
        assertFalse(TripFit().moves(emptyList(), 0, 0, 0))
    }

    @Test fun `the ends are framed until the route is in, in the order traveled`() {
        val s = MapUiState(directionsOpen = true, travelMode = TravelMode.DRIVE, myLocation = davis, selected = Place(id = "a", name = "A", location = sacramento))
        assertEquals(ends, TripFit.ends(s))
        assertEquals(ends.reversed(), TripFit.ends(s.copy(directionsReversed = true)))
        assertTrue(TripFit.ends(s.copy(directionsOpen = false)).isEmpty())
        assertTrue(TripFit.ends(s.copy(navigating = true)).isEmpty())
        val route = Route(polyline = ends, legs = emptyList(), distanceMeters = 1.0, durationSeconds = 1.0, durationInTrafficSeconds = null)
        assertTrue(TripFit.ends(s.copy(activeRoute = route)).isEmpty())
    }
}
