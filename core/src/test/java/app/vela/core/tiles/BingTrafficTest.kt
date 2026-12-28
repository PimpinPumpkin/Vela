package app.vela.core.tiles

import app.vela.core.config.Calibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BingTrafficTest {
    @Test fun aQuadkeyHasOneDigitPerZoomLevel() {
        assertEquals("213", BingTraffic.quadkey(3, 5, 3)) // the example in Bing's own tile documentation
        assertEquals("0", BingTraffic.quadkey(0, 0, 1))
        assertEquals("", BingTraffic.quadkey(0, 0, 0))
        assertEquals(14, BingTraffic.quadkey(2651, 6288, 14).length)
    }

    @Test fun aTileIsAskedOfOneOfFourHosts() {
        val path = Calibration.DEFAULT.bingTrafficPath
        assertEquals("https://t0-traffic.tiles.virtualearth.net/comp/ch/213?it=Z,TF&n=z", BingTraffic.url(path, 3, 3, 5))
        assertEquals("https://t3-traffic.tiles.virtualearth.net/comp/ch/212?it=Z,TF&n=z", BingTraffic.url(path, 3, 2, 5))
        assertEquals(4, BingTraffic.templates(path).toSet().size)
        assertTrue(BingTraffic.templates(path).all { "{quadkey}" in it })
    }

    @Test fun aPushedPathStaysOnTheHost() {
        assertTrue(BingTraffic.usablePath(BingTraffic.DEFAULT_PATH))
        assertFalse(BingTraffic.usablePath("/comp/ch/1?it=Z"))
        assertFalse(BingTraffic.usablePath("//other.example/{quadkey}"))
        assertFalse(BingTraffic.usablePath(".other.example/{quadkey}"))
    }
}
