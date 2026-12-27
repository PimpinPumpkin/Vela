package app.vela.core.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.hypot

/** The motion line of a recorded drive: level acceleration on axes fixed to the phone. */
class CarMotionTest {
    private fun line(up: FloatArray, a: FloatArray) = CarMotion().apply { repeat(20) { accel(a, up); turn(3.0) } }.second()!!.split(',')

    @Test fun `standing still, gravity leaves nothing on either axis`() {
        for (up in listOf(floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, .8f, .6f), floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 0f, 1f))) {
            val l = line(up, FloatArray(3) { up[it] * 9.81f })
            assertEquals(0.0, l[0].toDouble(), 0.002)
            assertEquals(0.0, l[1].toDouble(), 0.002)
            assertEquals(0.0, l[2].toDouble(), 0.01)
        }
    }

    @Test fun `a push along the road keeps its size however the phone is mounted`() {
        // Upright in portrait, the car's way out of the back of the screen (-z), 2 m/s2.
        val upright = line(floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 9.81f, -2f))
        assertEquals("x", upright[4])
        assertEquals(2.0, hypot(upright[0].toDouble(), upright[1].toDouble()), 0.002)
        // On its side: the top edge is level, so it is the axis.
        val onSide = line(floatArrayOf(1f, 0f, 0f), floatArrayOf(9.81f, 0f, -2f))
        assertEquals("y", onSide[4])
        assertEquals(2.0, hypot(onSide[0].toDouble(), onSide[1].toDouble()), 0.002)
        assertEquals(3.0, upright[3].toDouble(), 0.001)
    }

    @Test fun `each second starts over, and one with no reading has no line`() {
        val m = CarMotion()
        m.accel(floatArrayOf(1f, 9.81f, 0f), floatArrayOf(0f, 1f, 0f))
        assertEquals("1.000", m.second()!!.substringBefore(','))
        assertNull(m.second())
    }
}
