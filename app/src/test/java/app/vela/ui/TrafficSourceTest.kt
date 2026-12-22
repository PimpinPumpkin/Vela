package app.vela.ui

import app.vela.ui.map.trafficPictureDp
import app.vela.ui.map.trafficPictureMaxZoom
import app.vela.ui.map.trafficPictureStops
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Whom the Traffic layer asks, and how its pictures are drawn when the lines cannot be. */
class TrafficSourceTest {
    @Test fun googleUnlessItIsOffAndThenBingUnlessThatIsOffToo() {
        assertEquals(Traffic.Source.GOOGLE, Traffic.sourceFor(googleFree = false, bingAllowed = true))
        assertEquals(Traffic.Source.GOOGLE, Traffic.sourceFor(googleFree = false, bingAllowed = false))
        assertEquals(Traffic.Source.BING, Traffic.sourceFor(googleFree = true, bingAllowed = true))
        assertNull(Traffic.sourceFor(googleFree = true, bingAllowed = false))
    }

    @Test fun picturesAreNotAskedForPastTheirLastZoom() {
        assertEquals(16f, trafficPictureMaxZoom(bing = false), 0f)
        assertEquals(19f, trafficPictureMaxZoom(bing = true), 0f)
    }

    @Test fun aBingPictureIsOnePixelPerScreenPixel() {
        assertEquals(256, trafficPictureDp(bing = true, density = 1f))
        assertEquals(73, trafficPictureDp(bing = true, density = 3.5f))
        assertEquals(64, trafficPictureDp(bing = true, density = 4f))
        assertEquals(100, trafficPictureDp(bing = false, density = 3.5f))
    }

    @Test fun thePictureGainsColorFrom14To16() {
        assertArrayEquals(floatArrayOf(14f, 0.6f, 16f, 1f), trafficPictureStops(0.6f, 1f), 0f)
    }
}
