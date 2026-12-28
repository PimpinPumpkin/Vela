package app.vela.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the street paint's next box goes up, and where it lies ([StreetPaintFeed]). Numbers for a phone upright at zoom 16 in Davis: 425 m up and down on the screen, 190 to the sides. */
class StreetPaintFeedTest {
    private val m = 1 / 111_320.0
    private val lat = 38.5
    private val lng = -121.7
    private val c = Math.cos(Math.toRadians(lat))
    private val viewLat = 425 * m
    private val viewLng = 190 * m / c
    private val box = StreetPaintFeed.boxAt(lat, lng, 7, 3)
    private fun leftNorth(box: DoubleArray, at: Double, speed: Double) = StreetPaintFeed.left((box[2] - box[0]) / 2 - viewLat, at - (box[0] + box[2]) / 2, speed * m, 100 * m)

    /** The test pan: a finger at 2250 m/s for 247 m, its fling to 552 m, and back. */
    @Test fun aStrokeThereAndBackStaysInTheBox() {
        assertTrue(leftNorth(box, lat + 247 * m, 2250.0) > 0)
        assertTrue(leftNorth(box, lat + 552 * m, 0.0) > 0)
        assertTrue(leftNorth(box, lat + 305 * m, -2250.0) > 0)
    }

    @Test fun theNextBoxHoldsTheScreenWhereItGoesUpAndLastsAWhile() {
        for ((v, lasts) in listOf(1467.0 to 1000.0, 300.0 to 700.0)) {
            val next = StreetPaintFeed.next(box, lat + 1100 * m, lng, v * m, 0.0, viewLat, viewLng)
            assertTrue("$v rear", next.lat - viewLat >= next.box[0])
            assertTrue("$v ahead", leftNorth(next.box, next.lat + lasts * m, v) > 0)
        }
    }

    /** It is laid out within 750 m of the edge, or 1.5 s at a slow pace; not on a stroke that is only fast. */
    @Test fun itIsLaidOutOnlyWhenTheEdgeIsNear() {
        fun soon(north: Double, speed: Double) = StreetPaintFeed.comes((box[2] - box[0]) / 2 - viewLat, north * m, speed * m, 1.0)
        assertFalse(soon(247.0, 2250.0))
        assertTrue(soon(590.0, 1467.0))
        assertFalse(soon(590.0, 100.0))
        assertFalse(soon(590.0, -1467.0))
    }
}
