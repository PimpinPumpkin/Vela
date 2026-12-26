package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/**
 * The Cyber overlay's ground math against a synthetic pinhole camera (the scan intro's way, no
 * phone): rings come out as circles in meters, pillars stand up from their stops, the scan line
 * runs across the vehicle's width.
 */
class CyberFocusGroundTest {
    // A tilted camera: 8 px per meter across, 3 px per meter in depth, verticals lean up-screen.
    private fun cam(): GroundCam {
        val c = GroundCam()
        val h = doubleArrayOf(8.0, 0.0, 540.0, 0.0, 3.0, 1600.0, 0.0, -0.0006, 1.0)
        for (i in 0 until 9) c.h[i] = h[i]
        val hi = invert3(h)
        for (i in 0 until 9) c.hi[i] = hi[i]
        c.v[0] = 0.5; c.v[1] = -2.0; c.v[2] = -0.0002
        return c
    }

    private fun invert3(m: DoubleArray): DoubleArray {
        val det = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])
        return doubleArrayOf(
            (m[4] * m[8] - m[5] * m[7]) / det, (m[2] * m[7] - m[1] * m[8]) / det, (m[1] * m[5] - m[2] * m[4]) / det,
            (m[5] * m[6] - m[3] * m[8]) / det, (m[0] * m[8] - m[2] * m[6]) / det, (m[2] * m[3] - m[0] * m[5]) / det,
            (m[3] * m[7] - m[4] * m[6]) / det, (m[1] * m[6] - m[0] * m[7]) / det, (m[0] * m[4] - m[1] * m[3]) / det,
        )
    }

    @Test fun `a scan ring is a circle of meters on the ground`() {
        val cam = cam()
        val n = 40
        val out = FloatArray(2 * (n + 1))
        assertTrue(CyberGround.circle(cam, 12.0, -7.0, 60.0, out, n))
        val g = DoubleArray(2)
        for (i in 0..n) {
            assertTrue(cam.unproject(out[2 * i].toDouble(), out[2 * i + 1].toDouble(), g))
            assertEquals("ring point $i is 60 m from its center", 60.0, hypot(g[0] - 12.0, g[1] + 7.0), 0.05)
        }
        // Closed, and an ellipse on screen: the depth axis is squeezed.
        assertEquals(out[0], out[2 * n], 1e-3f)
        assertEquals(out[1], out[2 * n + 1], 1e-3f)
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in 0 until n) {
            minX = minOf(minX, out[2 * i]); maxX = maxOf(maxX, out[2 * i])
            minY = minOf(minY, out[2 * i + 1]); maxY = maxOf(maxY, out[2 * i + 1])
        }
        assertTrue("wider than tall in perspective", (maxX - minX) > 1.8f * (maxY - minY))
    }

    @Test fun `a ring that reaches behind the eye is refused`() {
        val cam = cam()
        val out = FloatArray(2 * 41)
        // The depth term 1 - 0.0006 y reaches zero at y = 1667 m: a ring around y = 1500 with r = 300 crosses it.
        assertFalse(CyberGround.circle(cam, 0.0, 1500.0, 300.0, out, 40))
    }

    @Test fun `a pillar stands up from its stop and leans with the vertical axis`() {
        val cam = cam()
        val ring = FloatArray(2 * 29)
        val o = FloatArray(6)
        assertTrue(CyberGround.pillar(cam, 30.0, 20.0, 8.0, 40.0, ring, 28, o))
        val base = FloatArray(2)
        assertTrue(cam.project(30.0, 20.0, 0.0, base, 0))
        assertEquals(base[0], o[CyberGround.CX], 1e-3f)
        assertEquals(base[1], o[CyberGround.BY], 1e-3f)
        assertTrue("the top is higher on screen than the base", o[CyberGround.TY] < o[CyberGround.BY] - 20f)
        assertTrue("and leans the way the vertical axis says (right)", o[CyberGround.TX] > o[CyberGround.CX])
        assertTrue("half width is the ring's: 8 m at 8 px per meter", o[CyberGround.RPX] in 55f..72f)
        assertTrue(o[CyberGround.RING_TOP] < o[CyberGround.BY])
        // Twice the height, about twice the rise.
        val o2 = FloatArray(6)
        assertTrue(CyberGround.pillar(cam, 30.0, 20.0, 8.0, 80.0, ring, 28, o2))
        val rise1 = o[CyberGround.BY] - o[CyberGround.TY]
        val rise2 = o2[CyberGround.BY] - o2[CyberGround.TY]
        assertEquals(2.0, (rise2 / rise1).toDouble(), 0.1)
    }

    @Test fun `a flat map gives a ring only, its top at the highest ring point`() {
        val cam = cam()
        val ring = FloatArray(2 * 29)
        val o = FloatArray(6)
        assertTrue(CyberGround.pillar(cam, 0.0, 0.0, 8.0, 0.0, ring, 28, o))
        assertEquals(o[CyberGround.RING_TOP], o[CyberGround.TY], 1e-3f)
        assertEquals(o[CyberGround.CX], o[CyberGround.TX], 1e-3f)
    }

    @Test fun `the scan line runs across the vehicle at right angles to its heading`() {
        val cam = cam()
        val o = FloatArray(4)
        // Heading east, 5 m ahead of the center: the line runs north to south at x = 5.
        assertTrue(CyberGround.crossLine(cam, 90.0, 5.0, 2.0, 1.6, o))
        val ground = FloatArray(4)
        assertTrue(cam.project(5.0, -2.0, 1.6, ground, 0))
        assertTrue(cam.project(5.0, 2.0, 1.6, ground, 2))
        // The left end (north of an east heading) comes first, so the ends are the ground pair swapped.
        for (i in 0 until 4) assertEquals(ground[(i + 2) % 4], o[i], 1e-2f)
        // A north-pointing vehicle: the line lies east to west, 6 m long on the ground.
        val a = DoubleArray(2)
        val b = DoubleArray(2)
        assertTrue(CyberGround.crossLine(cam, 0.0, 0.0, 3.0, 0.0, o))
        assertTrue(cam.unproject(o[0].toDouble(), o[1].toDouble(), a))
        assertTrue(cam.unproject(o[2].toDouble(), o[3].toDouble(), b))
        assertEquals(6.0, hypot(a[0] - b[0], a[1] - b[1]), 0.01)
        assertEquals(a[1], b[1], 0.01)
    }
}
