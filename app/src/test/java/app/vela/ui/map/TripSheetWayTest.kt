package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A run that names its stops only is laid on the track between them (Sacramento, made-up corner). */
class TripSheetWayTest {
    private val a = LatLng(38.5800, -121.5000)
    private val corner = LatLng(38.5800, -121.4940)
    private val b = LatLng(38.5840, -121.4940)
    private val track = listOf(a, LatLng(38.5800, -121.4970), corner, LatLng(38.5820, -121.4940), b)
    private val step = TransitStep(
        mode = TransitMode.TRAM,
        boardStop = TransitStopTime(name = "A", location = a),
        alightStop = TransitStopTime(name = "B", location = b),
    )

    @Test fun stopsOnlyFollowsTheTrack() = runBlocking {
        val laid = TripSheetWay.along(step, emptyList()) { _, classes -> assertEquals(TripSheetWay.RAILS, classes); listOf(track) }
        assertNotNull(laid)
        assertTrue(laid!!.path!!.any { kotlin.math.abs(it.lat - corner.lat) < 1e-5 && kotlin.math.abs(it.lng - corner.lng) < 1e-5 })
    }

    @Test fun aRunWithItsOwnPathAsksForNothing() = runBlocking {
        val shaped = step.copy(path = track)
        assertNull(TripSheetWay.along(shaped, emptyList()) { _, _ -> error("no request") })
    }

    @Test fun theLinesEndIsTheFarthestStationOfThatName() {
        val stations = listOf("Watt / I-80 bus stop" to corner, "Watt / I-80" to b, "Watt / Manlove" to LatLng(38.6500, -121.3800))
        assertEquals("Watt / I-80", TripSheetWay.terminus("Watt / I-80", a, stations)?.first)
    }

    @Test fun theWayAheadStartsAtTheStopOneCameFrom() {
        val (passed, ahead) = TripSheetWay.splitAt(track, corner)
        assertEquals(listOf(a, track[1], corner), passed)
        assertEquals(listOf(corner, track[3], b), ahead)
    }
}
