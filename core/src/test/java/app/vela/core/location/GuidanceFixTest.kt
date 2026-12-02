package app.vela.core.location

import android.location.Location
import android.location.LocationManager.GPS_PROVIDER
import android.location.LocationManager.NETWORK_PROVIDER
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GuidanceFixTest {
    private val davis = LatLng(38.5449, -121.7405)

    @Before fun clean() = GuidanceFix.reset()

    private fun take(t: Double) = GuidanceFix.take(davis, t, 5.0, 0.0, null, null, null, still = true)

    @Test
    fun aFixBothFeedsReceiveIsHandedToTheEngineOnce() {
        val first = take(10.0)
        val second = take(10.0)
        assertTrue(first.fresh)
        assertFalse(second.fresh)
        assertSame(first.out, second.out)
        assertTrue(take(11.0).fresh)
    }

    @Test
    fun withFreeFusedOffGuidanceGetsTheFixAsItCame() {
        val near = LatLng(38.5449, -121.7405)
        GuidanceFix.take(near, 1.0, 5.0, 0.0, null, null, null, still = true)
        GuidanceFix.take(near, 2.0, 5.0, 0.0, null, null, null, still = true)
        // A 70 m leap at rest: the filter refuses it, the raw feed hands it on.
        val leap = LatLng(38.5449, -121.7397)
        assertFalse(GuidanceFix.take(leap, 3.0, 5.0, 0.0, null, null, null, still = true).out.accepted)
        assertNull(GuidanceFix.forStart(leap, 3.0, 3.2))
        GuidanceFix.rawWhen = { true }
        val t = GuidanceFix.take(leap, 4.0, 5.0, 0.0, null, null, null, still = true)
        assertTrue(t.raw)
        assertTrue(t.out.accepted)
        assertSame(leap, t.out.position)
        assertSame(leap, GuidanceFix.forStart(leap, 4.0, 4.2)?.position)
        GuidanceFix.rawWhen = { false }
        assertFalse(GuidanceFix.take(leap, 5.0, 5.0, 0.0, null, null, null, still = true).raw)
    }

    @Test
    fun theCarFeedStandsDownOnlyWhileThePhoneFeeds() {
        assertFalse(GuidanceFix.phoneFeeding(1_000L))
        GuidanceFix.phoneFed(1_000L)
        assertTrue(GuidanceFix.phoneFeeding(1_000L + GuidanceFix.PHONE_FRESH_MS - 1))
        assertFalse(GuidanceFix.phoneFeeding(1_000L + GuidanceFix.PHONE_FRESH_MS))
    }

    @Test
    fun aCarStartUsesTheCurrentFixAfterNamingFinishes() {
        val next = LatLng(davis.lat, davis.lng + 0.0001)
        GuidanceFix.take(davis, 10.0, 5.0, 8.0, 0.5, 90.0, 4.0, still = false)
        val latest = GuidanceFix.take(next, 11.0, 5.0, 9.0, 0.5, 92.0, 4.0, still = false)
        val start = GuidanceFix.forStart(next, 11.0, 12.0)!!
        assertSame(latest.out.position, start.position)
        assertEquals(92.0, start.courseDeg!!, 0.0)
        assertNull(GuidanceFix.forStart(davis, 11.0, 12.0))
        assertNull(GuidanceFix.forStart(next, 10.0, 12.0))
        assertNull(GuidanceFix.forStart(next, 11.0, 10.9))
        assertNull(GuidanceFix.forStart(next, 11.0, 13.5))
    }

    @Test
    fun aNewerNetworkReadingCannotHideOrReplaceTheAcceptedGpsFixAtGo() {
        fun fix(source: String, point: LatLng, ms: Long) = object : Location(source) {
            override fun getProvider() = source
            override fun getLatitude() = point.lat
            override fun getLongitude() = point.lng
            override fun getTime() = ms
            override fun getElapsedRealtimeNanos() = ms * 1_000_000L
        }
        val fixes = mutableMapOf<String, Location>(
            GPS_PROVIDER to fix(GPS_PROVIDER, davis, 10_000L),
            NETWORK_PROVIDER to fix(NETWORK_PROVIDER, davis.copy(lat = davis.lat + 0.001), 10_250L),
        )
        GuidanceFix.take(davis, 10.0, 5.0, 12.0, 0.5, 90.0, 5.0, still = false)
        fun start() = gpsDriveStart(fixes::get) { 10_500_000_000L }
        val rolling = start()!!
        assertEquals(davis, rolling.position)
        assertEquals(90.0, rolling.courseDeg!!, 0.0)
        fixes.remove(GPS_PROVIDER)
        assertNull(start())
        fixes[GPS_PROVIDER] = fix(NETWORK_PROVIDER, davis, 10_000L)
        assertNull(start())
    }

    @Test
    fun aStoppedOrUntrustedFixCannotLendTheStartAnOlderCourse() {
        GuidanceFix.rawWhen = { true }
        fun fix(t: Double, speed: Double?, accuracy: Double?, courseAccuracy: Double?, speedAccuracy: Double = 0.5) =
            GuidanceFix.take(davis, t, accuracy, speed, speedAccuracy, 90.0, courseAccuracy, still = false)
        fix(1.0, 10.0, 5.0, 4.0)
        fix(2.0, 0.0, 5.0, 4.0)
        assertNull(GuidanceFix.forStart(davis, 2.0, 2.1)!!.courseDeg)
        fix(3.0, null, 5.0, 4.0)
        assertNull(GuidanceFix.forStart(davis, 3.0, 3.1)!!.courseDeg)
        fix(4.0, 10.0, 5.0, 80.0)
        assertNull(GuidanceFix.forStart(davis, 4.0, 4.1)!!.courseDeg)
        fix(5.0, 10.0, 40.0, 4.0)
        assertNull(GuidanceFix.forStart(davis, 5.0, 5.1)!!.courseDeg)
        fix(6.0, 10.0, 80.0, 4.0)
        assertNull(GuidanceFix.forStart(davis, 6.0, 6.1))
        fix(7.0, 3.0, 5.0, 4.0, speedAccuracy = 4.0)
        assertNull(GuidanceFix.forStart(davis, 7.0, 7.1)!!.courseDeg)
    }
}
