package app.vela.core.net

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleTransportTest {
    private val saved = GoogleTransport.platformLacksTls13

    @After fun restore() { GoogleTransport.platformLacksTls13 = saved }

    @Test fun `google hosts always ride the transport`() {
        for (lacks in listOf(true, false)) {
            GoogleTransport.platformLacksTls13 = lacks
            assertTrue(GoogleTransport.carries("www.google.com"))
            assertTrue(GoogleTransport.carries("lh3.googleusercontent.com"))
        }
    }

    @Test fun `the TLS 1_3 only routers ride it on a phone without TLS 1_3`() {
        GoogleTransport.platformLacksTls13 = true
        assertTrue(GoogleTransport.carries("routing.openstreetmap.de"))
        assertTrue(GoogleTransport.carries("valhalla1.openstreetmap.de"))
        assertTrue(GoogleTransport.carries("Routing.OpenStreetMap.de"))
    }

    @Test fun `a phone with TLS 1_3 keeps them on OkHttp`() {
        GoogleTransport.platformLacksTls13 = false
        assertFalse(GoogleTransport.carries("routing.openstreetmap.de"))
        assertFalse(GoogleTransport.carries("valhalla1.openstreetmap.de"))
    }

    @Test fun `every other host stays on OkHttp`() {
        GoogleTransport.platformLacksTls13 = true
        for (host in listOf("nominatim.openstreetmap.org", "photon.komoot.io", "tiles.openfreemap.org", "api.transitous.org", "openstreetmap.de")) {
            assertFalse(host, GoogleTransport.carries(host))
        }
    }
}
