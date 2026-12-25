package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The drive route list's live traffic under No Google: ratio, cap, base route, cache and timeout. Fixture trip: San Francisco. */
class RouteTrafficTest {
    /** The middle of the 200 m cell holding the fixture point, so a few meters of drift stay in the cell. */
    private fun cellMiddle(p: LatLng): LatLng {
        val dLat = RouteTraffic.BUCKET_M / 111_320.0
        val dLng = dLat / Math.cos(Math.toRadians(p.lat))
        return LatLng((Math.floor(p.lat / dLat) + 0.5) * dLat, (Math.floor(p.lng / dLng) + 0.5) * dLng)
    }
    private val ferry = cellMiddle(LatLng(37.7955, -122.3937))
    private val park = LatLng(37.7694, -122.4862)

    private fun route(meters: Double, seconds: Double, traffic: Double? = null) =
        Route(listOf(ferry, park), emptyList(), meters, seconds, traffic)

    private class Spy(val reply: TrafficTrip?, val throws: Boolean = false, val hang: Boolean = false) : TripFetch {
        var calls = 0
        override suspend fun fetch(origin: LatLng, dest: LatLng): TrafficTrip? {
            calls++
            if (hang) delay(60_000)
            if (throws) error("boom")
            return reply
        }
    }

    private fun bing(live: Double, meters: Double? = 13_222.0) = TrafficTrip(live, meters, EtaSource.BING)

    @Test fun ratioIsLiveOverFreeFlow() {
        assertEquals(1599.0 / 1400.0, RouteTraffic.ratio(1599.0, 1400.0)!!, 1e-9)
    }

    @Test fun ratioIsCappedAtThree() {
        assertEquals(3.0, RouteTraffic.ratio(9000.0, 1000.0)!!, 0.0)
        assertEquals(3.0, RouteTraffic.ratio(3000.0, 1000.0)!!, 0.0)
        assertEquals(2.9, RouteTraffic.ratio(2900.0, 1000.0)!!, 1e-9)
    }

    @Test fun ratioNullForUnusableTimes() {
        assertNull(RouteTraffic.ratio(0.0, 1000.0))
        assertNull(RouteTraffic.ratio(1000.0, 0.0))
        assertNull(RouteTraffic.ratio(Double.NaN, 1000.0))
        assertNull(RouteTraffic.ratio(1000.0, Double.POSITIVE_INFINITY))
    }

    @Test fun everyAlternativeIsScaledByTheSameRatio() {
        val a = route(13_000.0, 1400.0); val b = route(15_000.0, 1700.0); val c = route(16_000.0, 2000.0)
        val out = RouteTraffic.apply(listOf(a, b, c), bing(1540.0, 13_222.0))
        // closest to 13,222 m is the first route: 1540 / 1400 = 1.1
        for (r in out) assertEquals(1.1, r.trafficRatio!!, 1e-9)
        assertEquals(1700.0 * 1.1, out[1].durationInTrafficSeconds!!, 1e-9)
        assertEquals(1700.0, out[1].durationSeconds, 0.0)
        assertTrue(out.all { it.hasLiveTraffic })
    }

    @Test fun baseIsTheRouteClosestToTheSourcesLength() {
        val a = route(13_000.0, 1400.0); val b = route(15_000.0, 1700.0)
        assertSame(b, RouteTraffic.baseRoute(listOf(a, b), 14_800.0))
        val out = RouteTraffic.apply(listOf(a, b), bing(1870.0, 14_800.0))
        assertEquals(1870.0 / 1700.0, out[0].trafficRatio!!, 1e-9)
    }

    @Test fun baseIsTheFirstRouteWhenUnsure() {
        val a = route(13_000.0, 1400.0); val b = route(15_000.0, 1700.0)
        assertSame(a, RouteTraffic.baseRoute(listOf(a, b), null))
        // nothing within 25% of 30 km
        assertSame(a, RouteTraffic.baseRoute(listOf(a, b), 30_000.0))
        assertSame(a, RouteTraffic.baseRoute(listOf(a, b), 0.0))
    }

    @Test fun capAppliesToEveryRow() {
        val out = RouteTraffic.apply(listOf(route(13_000.0, 1000.0), route(14_000.0, 1100.0)), bing(5000.0, 13_100.0))
        assertEquals(3.0, out[0].trafficRatio!!, 1e-9)
        assertEquals(3300.0, out[1].durationInTrafficSeconds!!, 1e-9)
    }

    @Test fun unusableListsComeBackUntouched() {
        assertTrue(RouteTraffic.apply(emptyList(), bing(1500.0)).isEmpty())
        val live = listOf(route(13_000.0, 1400.0, traffic = 1500.0))
        assertSame(live, RouteTraffic.apply(live, bing(2000.0)))
        val zero = listOf(route(13_000.0, 0.0))
        assertSame(zero, RouteTraffic.apply(zero, bing(2000.0)))
    }

    @Test fun onDeviceRoutesKeepTheirPlainTime() {
        val r = route(13_000.0, 1400.0).copy(offline = true)
        assertNull(RouteTraffic.apply(listOf(r), bing(1540.0)).first().durationInTrafficSeconds)
    }

    @Test fun scaledRowsGetTheGoogleWordCuts() {
        val out = RouteTraffic.apply(listOf(route(13_000.0, 1000.0)), bing(1500.0, 13_000.0)).first()
        assertTrue(out.trafficRatio!! > 1.4) // heavy; 1.15 to 1.4 moderate; under it light
        val mild = RouteTraffic.apply(listOf(route(13_000.0, 1000.0)), bing(1100.0, 13_000.0)).first()
        assertTrue(mild.trafficRatio!! <= 1.15)
    }

    @Test fun cacheKeyCoversAboutTwoHundredMeters() {
        assertEquals(RouteTraffic.key(ferry, park), RouteTraffic.key(LatLng(ferry.lat + 0.0001, ferry.lng), park))
        assertNotEquals(RouteTraffic.key(ferry, park), RouteTraffic.key(LatLng(ferry.lat + 0.01, ferry.lng), park))
        assertNotEquals(RouteTraffic.key(ferry, park), RouteTraffic.key(park, ferry))
    }

    @Test fun oneRequestPerTripThenCacheForFiveMinutes() = runBlocking {
        var now = 1_000_000L
        val b = Spy(bing(1821.0))
        val src = RouteTrafficSource(b) { now }
        assertEquals(1821.0, src.trip(ferry, park)!!.liveSeconds, 0.0)
        assertEquals(1, src.requests)
        // a redraw, and the same trip from a few meters away: no new request
        src.trip(ferry, park); src.trip(LatLng(ferry.lat + 0.0001, ferry.lng), park)
        assertEquals(1, b.calls); assertEquals(1, src.requests)
        now += RouteTraffic.TTL_MS - 1
        src.trip(ferry, park)
        assertEquals(1, b.calls)
        now += 2
        src.trip(ferry, park)
        assertEquals(2, b.calls)
    }

    @Test fun failingOrSlowSourceGivesPlainTimesAndShortFailureCache() = runBlocking {
        var now = 0L
        val b = Spy(null)
        val src = RouteTrafficSource(b) { now }
        assertNull(src.trip(ferry, park))
        assertNull(src.trip(ferry, park)) // a redraw does not ask again
        assertEquals(1, b.calls)
        now += RouteTraffic.FAIL_TTL_MS + 1
        assertNull(src.trip(ferry, park))
        assertEquals(2, b.calls)
        assertNull(RouteTrafficSource(Spy(null, throws = true)) { 0L }.trip(ferry, park))
        assertNull(RouteTrafficSource(Spy(null, hang = true)) { 0L }.trip(ferry, park))
    }

    @Test fun nonsenseTimeIsDropped() = runBlocking {
        val src = RouteTrafficSource(Spy(bing(5.0))) { 0L } // 5 s over 7 km is impossible
        assertNull(src.trip(ferry, park))
    }
}
