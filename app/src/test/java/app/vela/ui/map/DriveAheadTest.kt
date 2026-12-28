package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveAheadTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)
    private val route = Route(polyline = listOf(davis, sacramento), legs = emptyList(), distanceMeters = 25_000.0, durationSeconds = 1_500.0, durationInTrafficSeconds = null)
    private var asked = 0
    private var clock = 0L
    private var reply = CompletableDeferred<List<Route>>()
    private val ahead = DriveAhead(CoroutineScope(Dispatchers.Unconfined), { clock }) { _, _, _ -> asked++; reply.await() }

    @Test fun oncePerPlaceAndJoinedWhileUnderWay() = runBlocking {
        val first = ahead.get(davis, sacramento, 0)
        assertSame(first, ahead.get(davis, sacramento, 0))
        assertSame(first, ahead.find(davis, sacramento, 0))
        assertNull(first.routes)
        reply.complete(listOf(route))
        assertEquals(listOf(route), first.reply.await())
        assertEquals(listOf(route), ahead.find(davis, sacramento, 0)?.routes)
        assertEquals(1, asked)
    }

    @Test fun thrownAwayAfterAMoveFiveMinutesOrAnotherChoice() {
        reply.complete(listOf(route))
        ahead.get(davis, sacramento, 0)
        assertNotNull(ahead.find(LatLng(davis.lat + 0.0010, davis.lng), sacramento, 0)) // 111 m
        assertNull(ahead.find(LatLng(davis.lat + 0.0016, davis.lng), sacramento, 0)) // 178 m
        assertNull(ahead.find(davis, davis, 0))
        assertNull(ahead.find(davis, sacramento, DriveAhead.avoidKey(tolls = true, highways = false, ferries = false)))
        clock = DriveAhead.KEEP_MS + 1
        assertNull(ahead.find(davis, sacramento, 0))
        ahead.get(davis, sacramento, 0)
        assertEquals(2, asked)
    }

    @Test fun anEmptyAnswerIsNotAskedAgainAndNotUsed() {
        reply.complete(emptyList())
        ahead.get(davis, sacramento, 0)
        ahead.get(davis, sacramento, 0)
        assertEquals(1, asked)
        assertNull(ahead.find(davis, sacramento, 0))
    }

    @Test fun whenAPageMayAsk() {
        fun may(mode: TravelMode = TravelMode.DRIVE, low: Boolean = false, google: Boolean = true, off: Boolean = false, from: LatLng? = davis, to: LatLng = sacramento, speed: Float = 0f) =
            DriveAhead.allowed(mode, low, google, off, from, to, speed)
        assertTrue(may())
        assertFalse(may(low = true))
        assertFalse(may(google = false))
        assertFalse(may(off = true))
        assertFalse(may(from = null))
        assertFalse(may(mode = TravelMode.TRANSIT))
        assertFalse(may(speed = 20f))
        assertFalse(may(to = LatLng(47.6, -122.3))) // Seattle: a reply of megabytes
    }
}
