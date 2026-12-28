package app.vela.ui.map.transit3d

import app.vela.core.model.LatLng
import app.vela.ui.VehicleTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cars of a train on curves: no car overlaps another and every car stays on the line (Davis fixture coordinates). */
class Transit3dTrackTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val kx = Transit3dPlace.M_PER_DEG * Math.cos(Math.toRadians(lat0))

    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / Transit3dPlace.M_PER_DEG, lng0 + e / kx)
    private fun east(p: LatLng) = (p.lng - lng0) * kx
    private fun north(p: LatLng) = (p.lat - lat0) * Transit3dPlace.M_PER_DEG

    private class Trk(val pts: List<LatLng>, val cum: DoubleArray, val total: Double)

    private fun trk(pts: List<LatLng>): Trk {
        val (cum, total) = VehicleTrack.trackLengths(pts)
        return Trk(pts, cum.toDoubleArray(), total)
    }

    /** The light rail car of the shipped mesh: 24 m long, 2.65 m wide, bogies 8.6 m from the center, 0.9 m between cars. */
    private val len = 24.0; private val wid = 2.65; private val anchor = 8.6; private val gap = 0.9

    /** A dense polyline: [e0],[n0] start, then straight [pre] m north, an arc of [r] m turning [turnDeg] (left or right), then [post] m straight on. */
    private fun curve(r: Double, turnDeg: Double, left: Boolean, pre: Double, post: Double, startHd: Double = 0.0): List<LatLng> {
        val out = ArrayList<LatLng>()
        var x = 0.0; var y = 0.0; var hd = Math.toRadians(startHd) // clockwise from north
        fun step(d: Double) { x += Math.sin(hd) * d; y += Math.cos(hd) * d; out.add(pt(x, y)) }
        out.add(pt(0.0, 0.0))
        var s = 0.0
        while (s < pre) { step(1.0); s += 1.0 }
        val total = Math.toRadians(turnDeg)
        val da = 1.0 / r * (if (left) -1.0 else 1.0)
        var a = 0.0
        while (a < total) { hd += da; step(1.0); a += 1.0 / r }
        s = 0.0
        while (s < post) { step(1.0); s += 1.0 }
        return out
    }

    private class Pose(val cx: Double, val cy: Double, val ux: Double, val uy: Double, val ax: Double, val ay: Double, val bx: Double, val by: Double)

    private fun placeCars(t: Trk, head: Double, n: Int): List<Pose> {
        val out = DoubleArray(3); val buf = DoubleArray(4)
        val poses = ArrayList<Pose>()
        for (k in 0 until n) {
            val front = head - k * (len + gap)
            assertTrue(Transit3dPlace.placeOnTrack(t.pts, t.cum, t.total, front, len / 2, anchor, -anchor, 1.0, out, buf))
            val hd = Math.toRadians(out[2])
            val c = LatLng(out[0], out[1])
            val ux = Math.sin(hd); val uy = Math.cos(hd)
            val cx = east(c); val cy = north(c)
            // The anchors are where the model puts its bogies: anchor meters ahead and behind the center.
            poses.add(Pose(cx, cy, ux, uy, cx + ux * anchor, cy + uy * anchor, cx - ux * anchor, cy - uy * anchor))
        }
        return poses
    }

    private fun corners(p: Pose): Array<DoubleArray> {
        val vx = -p.uy; val vy = p.ux
        val hl = len / 2; val hw = wid / 2
        return arrayOf(
            doubleArrayOf(p.cx + p.ux * hl + vx * hw, p.cy + p.uy * hl + vy * hw),
            doubleArrayOf(p.cx + p.ux * hl - vx * hw, p.cy + p.uy * hl - vy * hw),
            doubleArrayOf(p.cx - p.ux * hl - vx * hw, p.cy - p.uy * hl - vy * hw),
            doubleArrayOf(p.cx - p.ux * hl + vx * hw, p.cy - p.uy * hl + vy * hw),
        )
    }

    /** How deep two car bodies overlap (separating axis test): 0 when they are apart. */
    private fun penetration(a: Pose, b: Pose): Double {
        val ca = corners(a); val cb = corners(b)
        var best = Double.MAX_VALUE
        for (poly in arrayOf(ca, cb)) for (i in 0 until 4) {
            val ex = poly[(i + 1) % 4][0] - poly[i][0]; val ey = poly[(i + 1) % 4][1] - poly[i][1]
            val l = Math.hypot(ex, ey)
            val nx = -ey / l; val ny = ex / l
            var minA = Double.MAX_VALUE; var maxA = -Double.MAX_VALUE; var minB = Double.MAX_VALUE; var maxB = -Double.MAX_VALUE
            for (c in ca) { val d = c[0] * nx + c[1] * ny; minA = Math.min(minA, d); maxA = Math.max(maxA, d) }
            for (c in cb) { val d = c[0] * nx + c[1] * ny; minB = Math.min(minB, d); maxB = Math.max(maxB, d) }
            val o = Math.min(maxA, maxB) - Math.max(minA, minB)
            if (o <= 0.0) return 0.0
            best = Math.min(best, o)
        }
        return best
    }

    private fun distToLine(pts: List<LatLng>, x: Double, y: Double): Double {
        var best = Double.MAX_VALUE
        for (i in 0 until pts.size - 1) {
            val ax = east(pts[i]); val ay = north(pts[i]); val dx = east(pts[i + 1]) - ax; val dy = north(pts[i + 1]) - ay
            val t = (((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
            best = Math.min(best, Math.hypot(x - ax - dx * t, y - ay - dy * t))
        }
        return best
    }

    /** Runs a 3 car train along the whole line (every car on the line); returns (max overlap, max offset of a car center or bogie from the line). */
    private fun run(t: Trk): Pair<Double, Double> {
        var maxPen = 0.0; var maxOff = 0.0
        var head = 3 * (len + gap) + 5.0
        while (head < t.total - 15.0) {
            val cars = placeCars(t, head, 3)
            for (p in cars) {
                maxOff = Math.max(maxOff, distToLine(t.pts, p.cx, p.cy))
                maxOff = Math.max(maxOff, distToLine(t.pts, p.ax, p.ay))
                maxOff = Math.max(maxOff, distToLine(t.pts, p.bx, p.by))
            }
            for (k in 0 until cars.size - 1) maxPen = Math.max(maxPen, penetration(cars[k], cars[k + 1]))
            head += 0.5
        }
        return Pair(maxPen, maxOff)
    }

    @Test
    fun `a 90 degree curve of 60 m radius no car overlaps and every car stays within half a meter of the line`() {
        val (pen, off) = run(trk(curve(60.0, 90.0, left = false, pre = 120.0, post = 120.0)))
        assertEquals("overlap", 0.0, pen, 1e-9)
        assertTrue("offset $off", off < 0.5)
    }

    @Test
    fun `an S curve no car overlaps and every car stays within half a meter of the line`() {
        // Right 60 degrees on a 70 m radius, then left 60 degrees back.
        val first = curve(70.0, 60.0, left = false, pre = 120.0, post = 0.0)
        val e = east(first.last()); val n = north(first.last())
        val hd = Math.toRadians(60.0)
        val second = ArrayList<LatLng>(first)
        var x = e; var y = n; var h = hd
        var a = 0.0
        while (a < Math.toRadians(60.0)) { h -= 1.0 / 70.0; x += Math.sin(h); y += Math.cos(h); second.add(pt(x, y)); a += 1.0 / 70.0 }
        for (i in 0 until 120) { x += Math.sin(h); y += Math.cos(h); second.add(pt(x, y)) }
        val (pen, off) = run(trk(second))
        assertEquals("overlap", 0.0, pen, 1e-9)
        assertTrue("offset $off", off < 0.5)
    }

    @Test
    fun `a street corner with one vertex is rounded so the cars neither fold nor overlap`() {
        val corner = trk(listOf(pt(0.0, 0.0), pt(0.0, 200.0), pt(200.0, 200.0)))
        val (penRaw, _) = run(corner)
        assertTrue("the raw corner overlaps by $penRaw", penRaw > 0.3) // what the recording showed
        val sm = Transit3dTrack.smooth(corner.pts, corner.cum)
        assertNotNull(sm)
        val rounded = Trk(sm!!.pts, sm.cum, sm.total)
        val (pen, _) = run(rounded)
        assertEquals("overlap after rounding", 0.0, pen, 1e-9)
        // The rounded line stays within a corner radius of the feed's vertex and is a little shorter.
        assertTrue(sm.total < corner.total && sm.total > corner.total - 15.0)
        var far = 0.0
        for (p in sm.pts) far = Math.max(far, distToLine(corner.pts, east(p), north(p)))
        assertTrue("deviation $far", far < 10.6)
    }

    @Test
    fun `the rounded distance is continuous and ends where the track ends`() {
        val t = trk(listOf(pt(0.0, 0.0), pt(0.0, 200.0), pt(200.0, 200.0), pt(200.0, 50.0)))
        val sm = Transit3dTrack.smooth(t.pts, t.cum)!!
        assertEquals(0.0, sm.mapD(0.0), 1e-6)
        assertEquals(sm.total, sm.mapD(t.total), 1e-6)
        assertEquals(sm.total + 5.0, sm.mapD(t.total + 5.0), 1e-6)
        assertEquals(-5.0, sm.mapD(-5.0), 1e-6)
        var prev = sm.mapD(0.0)
        var d = 0.0
        while (d < t.total) {
            val m = sm.mapD(d)
            assertTrue("monotonic at $d", m >= prev - 1e-9)
            assertTrue("no jump at $d", m - prev < 0.6)
            prev = m; d += 0.5
        }
    }

    @Test
    fun `a straight or densely sampled track is left as it is`() {
        assertNull(trk(listOf(pt(0.0, 0.0), pt(0.0, 100.0), pt(0.0, 300.0))).let { Transit3dTrack.smooth(it.pts, it.cum) })
        val dense = trk(curve(80.0, 90.0, left = true, pre = 50.0, post = 50.0)) // 0.7 degree per vertex
        assertNull(Transit3dTrack.smooth(dense.pts, dense.cum))
    }
}

/** The focus ring is a thin outline sized to the vehicle, never a ground-sized disc. */
class Transit3dHaloTest {
    @Test
    fun `the ring spans the length plus a fifth and never over 1_3 times it`() {
        val out = DoubleArray(2)
        for (len in doubleArrayOf(12.2, 24.0, 74.7, 160.0)) {
            Transit3dPlace.haloRadii(len, 2.65, 0.0, out)
            assertEquals(len * 1.2, out[0] * 2, 1e-9)
            assertTrue(out[0] * 2 <= len * 1.3)
            assertTrue("across ${out[1]} along ${out[0]}", out[1] <= out[0])
        }
    }

    @Test
    fun `a far zoom vehicle keeps a visible ring width but never wider than the ring is long`() {
        val out = DoubleArray(2)
        Transit3dPlace.haloRadii(30.0, 3.0, 7.0, out)
        assertEquals(7.0, out[1], 1e-9)
        Transit3dPlace.haloRadii(10.0, 3.0, 50.0, out)
        assertEquals(out[0], out[1], 1e-9)
    }
}
