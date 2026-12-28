package app.vela.ui.map.transit3d

import app.vela.core.model.LatLng
import app.vela.ui.VehicleKind
import app.vela.ui.VehicleTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Transit3dPlaceTest {
    private val lat0 = 38.5449 // Davis
    private val lng0 = -121.7405
    private val kx = Transit3dPlace.M_PER_DEG * Math.cos(Math.toRadians(lat0))

    private fun pt(eastM: Double, northM: Double) = LatLng(lat0 + northM / Transit3dPlace.M_PER_DEG, lng0 + eastM / kx)
    private fun east(p: LatLng) = (p.lng - lng0) * kx
    private fun north(p: LatLng) = (p.lat - lat0) * Transit3dPlace.M_PER_DEG

    private fun track(vararg p: LatLng): Triple<List<LatLng>, DoubleArray, Double> {
        val pts = p.toList()
        val (cum, total) = VehicleTrack.trackLengths(pts)
        return Triple(pts, cum.toDoubleArray(), total)
    }

    @Test
    fun `a car on a straight track points along it and sits between its anchors`() {
        val (pts, cum, total) = track(pt(0.0, 0.0), pt(0.0, 500.0)) // due north
        val out = DoubleArray(3); val buf = DoubleArray(4)
        // A 24 m car, anchors +-8.6, front end at 200 m.
        assertTrue(Transit3dPlace.placeOnTrack(pts, cum, total, 200.0, 12.0, 8.6, -8.6, 1.0, out, buf))
        assertEquals(0.0, out[2], 0.5)
        val c = LatLng(out[0], out[1])
        assertEquals(188.0, north(c), 0.5) // center = front - half length
        assertEquals(0.0, east(c), 0.05)
    }

    @Test
    fun `cars of a train turn one by one through a right angle curve`() {
        // North 300 m, then east.
        val (pts, cum, total) = track(pt(0.0, 0.0), pt(0.0, 300.0), pt(300.0, 300.0))
        val out = DoubleArray(3); val buf = DoubleArray(4)
        val headings = DoubleArray(4)
        val head = 330.0 // the lead car's front is 30 m past the corner
        for (k in 0 until 4) {
            Transit3dPlace.placeOnTrack(pts, cum, total, head - k * 24.9, 12.0, 8.6, -8.6, 1.0, out, buf)
            headings[k] = out[2]
        }
        assertEquals(90.0, headings[0], 1.0)            // fully past the corner: east
        assertTrue(headings[1] in 1.0..89.0)            // straddling it: between
        assertEquals(0.0, headings[3], 1.0)             // still before it: north
        assertTrue(headings[0] > headings[1] && headings[1] >= headings[2] && headings[2] >= headings[3])
    }

    @Test
    fun `past the end of the track the car keeps the end direction`() {
        val (pts, cum, total) = track(pt(0.0, 0.0), pt(100.0, 0.0)) // due east, 100 m
        val out = DoubleArray(3); val buf = DoubleArray(4)
        assertTrue(Transit3dPlace.placeOnTrack(pts, cum, total, 120.0, 6.0, 3.5, -3.0, 1.0, out, buf))
        assertEquals(90.0, out[2], 0.5)
        assertEquals(114.0, east(LatLng(out[0], out[1])), 0.6)
        // And before its start (the rear cars of a train that just left).
        assertTrue(Transit3dPlace.placeOnTrack(pts, cum, total, -10.0, 6.0, 3.5, -3.0, 1.0, out, buf))
        assertEquals(-16.0, east(LatLng(out[0], out[1])), 0.6)
    }

    @Test
    fun `placement moves continuously as the vehicle advances no step at a vertex`() {
        val (pts, cum, total) = track(pt(0.0, 0.0), pt(0.0, 100.0), pt(30.0, 160.0), pt(30.0, 400.0))
        val out = DoubleArray(3); val buf = DoubleArray(4)
        var prevE = Double.NaN; var prevN = 0.0; var prevH = 0.0
        var s = 20.0
        while (s < 380.0) {
            Transit3dPlace.placeOnTrack(pts, cum, total, s, 6.1, 3.65, -3.15, 1.0, out, buf)
            val c = LatLng(out[0], out[1])
            if (!prevE.isNaN()) {
                val step = Math.hypot(east(c) - prevE, north(c) - prevN)
                assertTrue("step $step at $s", step < 0.2)          // 0.1 m of travel never moves the car more than 0.2 m
                var dh = Math.abs(out[2] - prevH); if (dh > 180) dh = 360 - dh
                assertTrue("turn $dh at $s", dh < 0.6)
            }
            prevE = east(c); prevN = north(c); prevH = out[2]
            s += 0.1
        }
    }

    @Test
    fun `legibility keeps a bus readable when zoomed out and is 1 at street zoom`() {
        assertEquals(1.0, Transit3dPlace.legibility(12.2, 0.1, 70.0, 4.0), 1e-9)
        assertEquals(70.0 * 0.5 / 12.2, Transit3dPlace.legibility(12.2, 0.5, 70.0, 4.0), 1e-9)
        assertEquals(4.0, Transit3dPlace.legibility(12.2, 5.0, 70.0, 4.0), 1e-9)
        // Continuous in the zoom: no pop as the map zooms.
        var prev = Transit3dPlace.legibility(12.2, 0.05, 70.0, 4.0)
        var m = 0.05
        while (m < 3.0) { val s = Transit3dPlace.legibility(12.2, m, 70.0, 4.0); assertTrue(Math.abs(s - prev) < 0.02); prev = s; m += 0.002 }
    }

    @Test
    fun `heading eases the short way round`() {
        val a = Transit3dPlace.easeAngle(350.0, 10.0, 16.0, 350.0)
        assertTrue(a > 350.0 || a < 10.0)
        assertEquals(10.0, Transit3dPlace.easeAngle(Double.NaN, 10.0, 16.0, 350.0), 1e-9)
        var h = 0.0
        repeat(400) { h = Transit3dPlace.easeAngle(h, 90.0, 16.0, 350.0) }
        assertEquals(90.0, h, 0.01)
    }

    @Test
    fun `consist length adds cars and the couplers between them`() {
        val len = FloatArray(Transit3dPlace.MESHES); val gap = FloatArray(Transit3dPlace.MESHES)
        len[Transit3dPlace.M_LRV] = 24f; gap[Transit3dPlace.M_LRV] = 0.9f
        assertEquals(3 * 24.0 + 2 * 0.9, Transit3dPlace.consistLength(Transit3dPlace.consist(VehicleKind.LRV), len, gap), 1e-6)
        assertEquals(4 * 24.0 + 3 * 0.9, Transit3dPlace.consistLength(Transit3dPlace.consist(VehicleKind.kindOfRouteType(0, 4)), len, gap), 1e-6)
    }
}
