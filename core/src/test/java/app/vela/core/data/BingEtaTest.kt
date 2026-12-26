package app.vela.core.data

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bing driving time parser, session-key throttle and sanity guard. Fixture trip: Davis to Sacramento. */
class BingEtaTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)

    @Test fun urlCarriesEndpointsAndTrafficOptions() {
        val u = BingEta.url(davis, sacramento, "KEY123")
        assertTrue(u.startsWith("https://dev.virtualearth.net/REST/v1/Routes/Driving?"))
        assertTrue(u.contains("wp.0=38.5449,-121.7405"))
        assertTrue(u.contains("wp.1=38.5816,-121.4944"))
        assertTrue(u.contains("optimize=timeWithTraffic"))
        assertTrue(u.contains("routeAttributes=routeSummariesOnly"))
        assertTrue(u.endsWith("&key=KEY123"))
    }

    @Test fun bingKeyRefetchIsOncePerHour() {
        assertTrue(BingEta.mayFetchKey(1_000L, null))
        assertFalse(BingEta.mayFetchKey(1_000L + 59 * 60_000L, 1_000L))
        assertTrue(BingEta.mayFetchKey(1_000L + 60 * 60_000L, 1_000L))
    }

    @Test fun bingParsers() {
        val page = "<html>...\"dynamicProperties\":{\"sessionKey\":\"TOKENTOKENTOKENTOKENTOKENTOKENTOKEN\",\"x\":1}..."
        assertEquals("TOKENTOKENTOKENTOKENTOKENTOKENTOKEN", BingEta.parseKey(page))
        assertNull(BingEta.parseKey("<html>no key</html>"))
        val body = """{"authenticationResultCode":"ValidCredentials","resourceSets":[{"estimatedTotal":1,"resources":[{"distanceUnit":"Kilometer","durationUnit":"Second","travelDistance":13.143,"travelDuration":1602,"travelDurationTraffic":1985}]}],"statusCode":200}"""
        val (t, meters) = BingEta.parseTrip(body)!!
        assertEquals(1985.0, t.live, 0.0)
        assertEquals(1602.0, t.typical!!, 0.0)
        assertEquals(13_143.0, meters!!, 1e-6)
        assertEquals(1985.0 / 1602.0, t.ratio!!, 1e-9)
        assertEquals(1985.0, BingEta.parseRoute(body)!!.live, 0.0)
        assertNull(BingEta.parseRoute("""{"statusCode":401}"""))
        assertNull(BingEta.parseRoute("not json"))
    }

    @Test fun sanityGuardBounds() {
        // 15 km straight: floor 15000/50 = 300 s, ceiling 3 * 15000 / (15/3.6) = 10800 s.
        assertFalse(EtaSanity.plausible(299.0, 15_000.0))
        assertTrue(EtaSanity.plausible(300.0, 15_000.0))
        assertTrue(EtaSanity.plausible(10_800.0, 15_000.0))
        assertFalse(EtaSanity.plausible(10_801.0, 15_000.0))
        assertTrue(EtaSanity.plausible(1500.0, 200.0)) // a short hop is never refused for being slow
        assertFalse(EtaSanity.plausible(0.0, 200.0))
        assertFalse(EtaSanity.plausible(Double.NaN, 200.0))
        assertNull(EtaSanity.typicalOrNull(0.0, 1000.0))
        assertNull(EtaSanity.typicalOrNull(5000.0, 1000.0))
        assertEquals(800.0, EtaSanity.typicalOrNull(800.0, 1000.0)!!, 0.0)
    }
}
