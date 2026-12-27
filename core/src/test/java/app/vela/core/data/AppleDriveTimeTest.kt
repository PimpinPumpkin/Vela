package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.placedata.AppleSuggest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Apple's time first for the drive route list, Bing's when Apple has none. */
class AppleDriveTimeTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)

    private fun trip(source: EtaSource, seconds: Double?) = TripFetch { _, _ -> seconds?.let { TrafficTrip(it, 25_000.0, source) } }

    @Test fun appleAnswersAloneWhenItCan() = runBlocking {
        val src = RouteTrafficSource(trip(EtaSource.BING, 1_500.0), trip(EtaSource.APPLE, 1_400.0))
        assertEquals(EtaSource.APPLE, src.trip(davis, sacramento)?.source)
        assertEquals(1, src.requests)
    }

    @Test fun bingFollowsWhenAppleHasNothing() = runBlocking {
        val src = RouteTrafficSource(trip(EtaSource.BING, 1_500.0), trip(EtaSource.APPLE, null))
        assertEquals(EtaSource.BING, src.trip(davis, sacramento)?.source)
        assertEquals(2, src.requests)
    }

    @Test fun anImpossibleTimeIsNoAnswer() = runBlocking {
        assertNull(RouteTrafficSource(null, trip(EtaSource.APPLE, 5.0)).trip(davis, sacramento))
    }

    @Test fun readsSecondsAndMeters() {
        val drive = AppleSuggest.parseDrive("""{"etas":[{"expectedTravelTimeSeconds":1400,"distanceMeters":25000,"staticTravelTimeSeconds":1200}]}""")!!
        assertEquals(1_400.0, drive.seconds, 0.0)
        assertEquals(25_000.0, drive.meters!!, 0.0)
        assertNull(AppleSuggest.parseDrive("""{"etas":[]}"""))
    }

    @Test fun aLongTripIsNotAsked() = runBlocking {
        var asked = 0
        val apple = AppleSuggest({ _, _ -> asked++; null })
        assertNull(apple.drive(davis, LatLng(34.05, -118.24)))
        assertEquals(0, asked)
    }
}
