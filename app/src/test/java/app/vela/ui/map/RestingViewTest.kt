package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A drive's map that has left the car and stands still ([RestingView], SPEC 4.7 Frame rate). */
class RestingViewTest {
    private val ms = 1_000_000L
    private fun RestingView.at(ms: Long, zoom: Double = 10.0, padBottom: Double = 0.0) =
        still(38.5449, -121.7405, zoom, 0.0, 0.0, 0.0, padBottom, ms * this@RestingViewTest.ms)

    @Test fun `a view rests once it has stood still for a while, and not at first sight`() {
        val v = RestingView()
        assertFalse(v.at(1_000))
        assertFalse(v.at(1_299))
        assertTrue(v.at(1_300))
    }

    @Test fun `any move of the camera ends the rest at once`() {
        val v = RestingView()
        v.at(1_000)
        assertTrue(v.at(2_000))
        assertFalse(v.at(2_008, zoom = 10.01))
        assertFalse(v.at(2_200, zoom = 10.01))
        assertTrue(v.at(2_308, zoom = 10.01))
        assertFalse(v.at(2_316, zoom = 10.01, padBottom = 40.0)) // a sheet on the move carries the map
    }

    @Test fun `far out the arrow is written about once a second, close in on every step`() {
        fun writes(pxPerS: Float): Int {
            val v = RestingView()
            return (0..300).count { v.arrowDue(100f + pxPerS * it / 30f, 200f, 90.0, 1_000 * ms + it * 1_000 * ms / 30) }
        }
        assertEquals(10, writes(1f), 1)
        assertEquals(301, writes(60f))
    }

    @Test fun `a turn is written, and a car that stands still once a second`() {
        val v = RestingView()
        assertTrue(v.arrowDue(5f, 5f, 359.5, 0))
        assertFalse(v.arrowDue(5f, 5f, 0.2, 100 * ms)) // 0.7 degrees over north
        assertTrue(v.arrowDue(5f, 5f, 1.0, 200 * ms))
        assertFalse(v.arrowDue(5f, 5f, 1.0, 1_100 * ms))
        assertTrue(v.arrowDue(5f, 5f, 1.0, 1_200 * ms))
    }

    private fun assertEquals(want: Int, got: Int, within: Int) = assertTrue("$got, not about $want", got in want - within..want + within)
}
