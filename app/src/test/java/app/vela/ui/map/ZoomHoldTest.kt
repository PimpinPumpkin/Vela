package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.floor

class ZoomHoldTest {
    @Test fun `zooming in, the tiles stay those of the zoom it began at`() {
        for (now in listOf(16.0, 16.4, 16.89)) assertEquals("still in it: $now", 0.0, ZoomHold.shift(16.0, now), 0.0)
        for (now in listOf(16.95, 17.0, 17.6, 18.9)) assertEquals("$now", 16, floor(now + ZoomHold.shift(16.3, now)).toInt())
        assertTrue(18.2 + ZoomHold.shift(16.0, 18.2) < 16.93)
        assertEquals("a move that begins near the next zoom", 16, floor(17.1 + ZoomHold.shift(16.97, 17.1)).toInt())
    }

    @Test fun `a flight asks for the zoom of its end and for none it only passes`() {
        fun tiles(now: Double, goal: Double) = floor(now + ZoomHold.flight(8.06, now, goal)).toInt()
        for (now in listOf(8.06, 8.5, 9.4, 10.0, 11.9, 12.2)) assertEquals("$now", 8, tiles(now, 13.0))
        for (now in listOf(12.35, 12.8, 13.0)) assertEquals("$now", 13, tiles(now, 13.0))
        assertEquals("the end inside a whole zoom", listOf(8, 14, 14), listOf(13.5, 13.8, 14.3).map { tiles(it, 14.4) })
        assertEquals("nothing on the way out, whose lowest point is where it is", 0.0, ZoomHold.flight(11.2, 11.2, 13.0), 0.0)
    }
}
