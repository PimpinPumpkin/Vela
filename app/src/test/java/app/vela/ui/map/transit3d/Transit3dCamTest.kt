package app.vela.ui.map.transit3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Transit3dCamTest {
    private val w = 1080.0
    private val h = 2316.0

    /** A synthetic pinhole camera at [eye] looking at the origin (z up), focal [f] px, principal point at the screen center. */
    private fun pinhole(eye: DoubleArray, f: Double): DoubleArray {
        val fwd = doubleArrayOf(-eye[0], -eye[1], -eye[2]).let { norm(it) }
        val upW = doubleArrayOf(0.0, 0.0, 1.0)
        val right = norm(cross(fwd, upW))
        val down = cross(fwd, right) // screen y grows downward
        // Camera rows: x = right, y = down, z = forward.
        val r = arrayOf(right, down, fwd)
        val t = DoubleArray(3) { i -> -(r[i][0] * eye[0] + r[i][1] * eye[1] + r[i][2] * eye[2]) }
        val k = arrayOf(doubleArrayOf(f, 0.0, w / 2), doubleArrayOf(0.0, f, h / 2), doubleArrayOf(0.0, 0.0, 1.0))
        val p = DoubleArray(12)
        for (row in 0 until 3) for (c in 0 until 4) {
            var s = 0.0
            for (j in 0 until 3) s += k[row][j] * (if (c < 3) r[j][c] else t[j])
            p[row * 4 + c] = s
        }
        return p
    }

    private fun norm(a: DoubleArray): DoubleArray { val l = Math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]); return doubleArrayOf(a[0] / l, a[1] / l, a[2] / l) }
    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

    @Test
    fun `the eye falls out of the projection`() {
        val e = doubleArrayOf(40.0, -300.0, 420.0)
        val p = pinhole(e, 1.5 * h)
        val out = DoubleArray(3)
        assertTrue(Transit3dCam.eye(p, out))
        assertEquals(40.0, out[0], 1e-6); assertEquals(-300.0, out[1], 1e-6); assertEquals(420.0, out[2], 1e-6)
    }

    @Test
    fun `the GL matrix lands every point where the screen projection does depth inside the planes`() {
        val p = pinhole(doubleArrayOf(0.0, -350.0, 600.0), 1.5 * h)
        val m = FloatArray(16)
        val wNear = 100.0; val wFar = 3000.0
        assertTrue(Transit3dCam.fromProjection(p, w, h, wNear, wFar, m))
        val px = FloatArray(2)
        for ((x, y, z) in listOf(Triple(0.0, 0.0, 0.0), Triple(25.0, 40.0, 3.2), Triple(-60.0, 120.0, 0.0), Triple(10.0, -80.0, 4.5))) {
            assertTrue(Transit3dCam.project(p, x, y, z, px, 0))
            val cx = m[0] * x + m[4] * y + m[8] * z + m[12]
            val cy = m[1] * x + m[5] * y + m[9] * z + m[13]
            val cz = m[2] * x + m[6] * y + m[10] * z + m[14]
            val cw = m[3] * x + m[7] * y + m[11] * z + m[15]
            assertEquals(2 * px[0] / w - 1, cx / cw, 2e-4)
            assertEquals(1 - 2 * px[1] / h, cy / cw, 2e-4)
            val nz = cz / cw
            assertTrue("depth $nz", nz > -1f && nz < 1f)
        }
    }

    @Test
    fun `nearer points get smaller depth the depth test works`() {
        val p = pinhole(doubleArrayOf(0.0, -350.0, 600.0), 1.5 * h)
        val m = FloatArray(16)
        assertTrue(Transit3dCam.fromProjection(p, w, h, 100.0, 3000.0, m))
        fun ndcZ(x: Double, y: Double, z: Double): Double {
            val cz = m[2] * x + m[6] * y + m[10] * z + m[14]; val cw = m[3] * x + m[7] * y + m[11] * z + m[15]
            return (cz / cw).toDouble()
        }
        // A roof is nearer the eye than the ground under it; a far vehicle is deeper than a near one.
        assertTrue(ndcZ(0.0, 0.0, 3.0) < ndcZ(0.0, 0.0, 0.0))
        assertTrue(ndcZ(0.0, -100.0, 0.0) < ndcZ(0.0, 200.0, 0.0))
    }

    @Test
    fun `bad inputs make no matrix`() {
        val p = pinhole(doubleArrayOf(0.0, -350.0, 600.0), 1.5 * h)
        assertFalse(Transit3dCam.fromProjection(p, 0.0, h, 1.0, 2.0, FloatArray(16)))
        assertFalse(Transit3dCam.fromProjection(p, w, h, 2.0, 1.0, FloatArray(16)))
        assertFalse(Transit3dCam.eye(DoubleArray(12), DoubleArray(3)))
    }
}
