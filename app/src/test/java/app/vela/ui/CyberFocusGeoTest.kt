package app.vela.ui

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CyberFocusGeoTest {
    private val degM = 6_371_000.0 * Math.PI / 180.0

    /** A line from (0, 0) through [legs] (meters east, meters north), a vertex every 50 m on the way, at the equator. */
    private fun route(vararg legs: Pair<Double, Double>): Triple<List<LatLng>, DoubleArray, Double> {
        val pts = ArrayList<LatLng>()
        var x = 0.0
        var y = 0.0
        pts += LatLng(0.0, 0.0)
        for ((dx, dy) in legs) {
            val len = Math.hypot(dx, dy)
            val n = Math.ceil(len / 50.0).toInt()
            for (i in 1..n) pts += LatLng((y + dy * i / n) / degM, (x + dx * i / n) / degM)
            x += dx; y += dy
        }
        val (cum, total) = VehicleTrack.trackLengths(pts)
        return Triple(pts, cum.toDoubleArray(), total)
    }

    /** Ray casting on the ring (lng/lat pairs scaled to meters). */
    private fun inside(r: CyberGeo.Ring, eastM: Double, northM: Double): Boolean {
        var c = false
        var j = r.n - 1
        for (i in 0 until r.n) {
            val xi = r.xy[2 * i] * degM; val yi = r.xy[2 * i + 1] * degM
            val xj = r.xy[2 * j] * degM; val yj = r.xy[2 * j + 1] * degM
            if ((yi > northM) != (yj > northM) && eastM < (xj - xi) * (northM - yi) / (yj - yi) + xi) c = !c
            j = i
        }
        return c
    }

    private fun simple(r: CyberGeo.Ring) =
        CyberGeo.isSimple(DoubleArray(r.n) { r.xy[2 * it] * degM }, DoubleArray(r.n) { r.xy[2 * it + 1] * degM }, r.n)

    @Test fun `a straight corridor is 120 m each side, closed, and holds the line but not ground 200 m away`() {
        val (pts, cum, total) = route(2000.0 to 0.0)
        val ring = CyberGeo.corridorRing(pts, cum, total, 100.0, 1100.0)
        assertNotNull(ring)
        ring!!
        assertEquals(ring.xy[0], ring.xy[2 * (ring.n - 1)], 0.0)
        assertEquals(ring.xy[1], ring.xy[2 * (ring.n - 1) + 1], 0.0)
        for (i in 0 until ring.n) assertEquals(120.0, Math.abs(ring.xy[2 * i + 1] * degM), 0.01)
        assertTrue(inside(ring, 600.0, 0.0))
        assertTrue(inside(ring, 600.0, 110.0))
        assertTrue(inside(ring, 600.0, -110.0))
        assertFalse(inside(ring, 600.0, 130.0))
        assertFalse(inside(ring, 600.0, 200.0))
        assertFalse(inside(ring, 50.0, 0.0))   // behind the start of the slice
        assertFalse(inside(ring, 1200.0, 0.0)) // past its end
    }

    @Test fun `a right angle folds the buffer at 100 m spacing and the next spacing fixes it`() {
        val (pts, cum, total) = route(1000.0 to 0.0, 0.0 to 1000.0)
        // The corner lands on a sample and 120 m of width over a 90 degree turn needs more than 100 m of line: the inner side loops.
        assertNull(CyberGeo.corridorRing(pts, cum, total, 0.0, total, stepM = 100.0))
        val ring = CyberGeo.corridor(pts, cum, total, 80.0)
        assertNotNull(ring)
        ring!!
        assertTrue(simple(ring))
        assertTrue(inside(ring, 500.0, 0.0))
        assertTrue(inside(ring, 1000.0, 500.0))
        assertTrue(inside(ring, 1000.0, 0.0))
        assertTrue(inside(ring, 1100.0, -100.0))   // the outer corner
        assertTrue(inside(ring, 910.0, 90.0))      // the inner side
        assertFalse(inside(ring, 800.0, 300.0))    // inside the L, well clear of both legs
        assertFalse(inside(ring, 1300.0, 500.0))
    }

    @Test fun `a folded buffer is refused and the corridor falls back to a coarser spacing or none`() {
        // A bowtie: two edges cross.
        val bx = doubleArrayOf(0.0, 10.0, 0.0, 10.0, 0.0)
        val by = doubleArrayOf(0.0, 10.0, 10.0, 0.0, 0.0)
        assertFalse(CyberGeo.isSimple(bx, by, 5))
        val sx = doubleArrayOf(0.0, 10.0, 10.0, 0.0, 0.0)
        val sy = doubleArrayOf(0.0, 0.0, 10.0, 10.0, 0.0)
        assertTrue(CyberGeo.isSimple(sx, sy, 5))
        // A real route that turns back on itself in 40 m: whatever comes back is a simple ring.
        val (pts, cum, total) = route(300.0 to 0.0, 5.0 to 40.0, -300.0 to 5.0)
        val r = CyberGeo.corridor(pts, cum, total, 0.0)
        if (r != null) assertTrue(simple(r))
    }

    @Test fun `a route shorter than 20 m has no corridor and the dim json is empty then`() {
        val (pts, cum, total) = route(10.0 to 0.0)
        assertNull(CyberGeo.corridor(pts, cum, total, 0.0))
        assertEquals(VehicleJson.EMPTY, CyberGeo.dimJson(StringBuilder(), null))
    }

    @Test fun `the dim json is the world with the corridor as a hole, valid json`() {
        val (pts, cum, total) = route(1500.0 to 0.0)
        val ring = CyberGeo.corridor(pts, cum, total, 200.0)!!
        val text = CyberGeo.dimJson(StringBuilder(), ring)
        val o = org.json.JSONObject(text)
        val rings = o.getJSONArray("features").getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates")
        assertEquals(2, rings.length())
        assertEquals(5, rings.getJSONArray(0).length())
        assertEquals(ring.n, rings.getJSONArray(1).length())
    }

    @Test fun `the corridor starts 80 m behind the vehicle and stops 6 km ahead`() {
        val (pts, cum, total) = route(10000.0 to 0.0)
        val r = CyberGeo.corridor(pts, cum, total, 1000.0)!!
        var minX = 1e18
        var maxX = -1e18
        for (i in 0 until r.n) { val x = r.xy[2 * i] * degM; minX = Math.min(minX, x); maxX = Math.max(maxX, x) }
        assertEquals(920.0, minX, 1.0)
        assertEquals(7000.0, maxX, 1.0)
        assertTrue(r.n <= 2 * CyberGeo.CORRIDOR_MAX_SAMPLES + 1)
    }

    @Test fun `packets are evenly spaced, wrap, and fade in and out at the ends`() {
        val t = 1234L
        val ph = (0 until CyberGeo.PACKETS).map { CyberGeo.packetPhase(t, it) }.sorted()
        for (i in 1 until ph.size) assertEquals(1.0 / CyberGeo.PACKETS, ph[i] - ph[i - 1], 1e-9)
        for (p in ph) assertTrue(p in 0.0..1.0)
        // One period later the same places; a quarter period moves every packet a quarter of the run.
        assertEquals(CyberGeo.packetPhase(t, 1), CyberGeo.packetPhase(t + CyberGeo.PACKET_PERIOD_MS, 1), 1e-9)
        val q = CyberGeo.packetPhase(t + CyberGeo.PACKET_PERIOD_MS / 4, 0) - CyberGeo.packetPhase(t, 0)
        assertEquals(0.25, if (q < 0) q + 1 else q, 1e-9)
        assertEquals(0.0, CyberGeo.packetAlpha(0.0), 1e-9)
        assertEquals(1.0, CyberGeo.packetAlpha(0.5), 1e-9)
        assertEquals(0.0, CyberGeo.packetAlpha(1.0), 1e-9)
        assertTrue(CyberGeo.packetAlpha(0.05) in 0.4..0.6)
        // Negative clocks still land in 0..1.
        assertTrue(CyberGeo.packetPhase(-500L, 2) in 0.0..1.0)
    }

    @Test fun `the packets run to the next stop, kept between 120 and 700 m and never past the end of the line`() {
        assertEquals(0.0, CyberGeo.packetSpanM(20.0, 100.0), 0.0)
        assertEquals(300.0, CyberGeo.packetSpanM(5000.0, 300.0), 0.0)
        assertEquals(120.0, CyberGeo.packetSpanM(5000.0, 60.0), 0.0)
        assertEquals(700.0, CyberGeo.packetSpanM(5000.0, 4000.0), 0.0)
        assertEquals(500.0, CyberGeo.packetSpanM(5000.0, null), 0.0)
        assertEquals(90.0, CyberGeo.packetSpanM(90.0, 300.0), 0.0)
    }

    @Test fun `ghost colors lose saturation and fade with distance`() {
        val g = CyberGeo.desaturate("#ff0000", 0.0)
        assertEquals(g.substring(1, 3), g.substring(3, 5))
        assertEquals(g.substring(3, 5), g.substring(5, 7))
        assertEquals("#ff0000", CyberGeo.desaturate("#ff0000", 1.0))
        assertEquals("nope", CyberGeo.desaturate("nope", 0.5))
        val half = VehicleShapes.parse(CyberGeo.desaturate("#2060c0", 0.35))!!
        val orig = VehicleShapes.parse("#2060c0")!!
        assertTrue(Math.abs((half shr 16 and 255) - (half and 255)) < Math.abs((orig shr 16 and 255) - (orig and 255)))
        for (i in 1 until CyberGeo.GHOST_FADE.size) assertTrue(CyberGeo.GHOST_FADE[i] < CyberGeo.GHOST_FADE[i - 1])
        assertEquals(CyberGeo.GHOST_FADE.size - 1, CyberGeo.GHOST_BANDS_M.size)
    }

    @Test fun `the route features are the way ahead and three fading bands behind`() {
        val (pts, cum, total) = route(3000.0 to 0.0)
        val r = VehicleFocus.Route("v", "t", "H", "#336699", pts, cum, total, emptyList(), DoubleArray(0), true)
        val f = CyberFocus.lineFeatures(r, "#336699", 1500.0, true)
        assertEquals(listOf("ahead", "behind", "behind", "behind"), f.map { it.getStringProperty("part") })
        assertEquals(listOf(0.55, 0.32, 0.14), f.drop(1).map { Math.round(it.getNumberProperty("fade").toDouble() * 100) / 100.0 })
        // A vehicle 100 m from the start has only the first band; off the line, only the way ahead.
        assertEquals(listOf("ahead", "behind"), CyberFocus.lineFeatures(r, "#336699", 100.0, true).map { it.getStringProperty("part") })
        assertEquals(listOf("ahead"), CyberFocus.lineFeatures(r, "#336699", 0.0, false).map { it.getStringProperty("part") })
    }

    @Test fun `the lock-on scales from 1_6 to 1 in 600 ms and the ring leaves and fades once`() {
        assertEquals(1.6f, CyberGeo.lockScale(0f), 1e-4f)
        assertEquals(1f, CyberGeo.lockScale(600f), 1e-4f)
        assertEquals(1f, CyberGeo.lockScale(5000f), 1e-4f)
        var prev = 2f
        for (ms in 0..600 step 50) { val s = CyberGeo.lockScale(ms.toFloat()); assertTrue(s <= prev); prev = s }
        assertEquals(0f, CyberGeo.lockAlpha(0f), 0f)
        assertEquals(1f, CyberGeo.lockAlpha(150f), 0f)
        assertEquals(0, CyberGeo.labelChars(100f, 9))
        assertEquals(9, CyberGeo.labelChars(700f, 9))
        assertEquals(0f, CyberGeo.ringFrac(0f), 1e-6f)
        assertEquals(1f, CyberGeo.ringFrac(1100f), 1e-6f)
        assertEquals(0f, CyberGeo.ringFrac(100f, 140f), 1e-6f)
        assertEquals(0f, CyberGeo.ringAlpha(0f), 0f)
        assertEquals(0f, CyberGeo.ringAlpha(1100f), 0f)
        assertTrue(CyberGeo.ringAlpha(300f) > CyberGeo.ringAlpha(800f))
        assertEquals(-0.5f, CyberGeo.sweepPos(0f), 1e-6f)
        assertEquals(0f, CyberGeo.sweepPos(1000f), 1e-6f)
        assertEquals(-0.5f, CyberGeo.sweepPos(2000f), 1e-6f)
    }

    @Test fun `countdown and chip text`() {
        assertEquals("02:14", CyberGeo.countdown(134))
        assertEquals("00:00", CyberGeo.countdown(-5))
        assertEquals("59:59", CyberGeo.countdown(3599))
        assertEquals("1:00:00", CyberGeo.countdown(3600))
        assertEquals("00:07", CyberGeo.countdown(7))
        assertEquals("CENTRAL  02:14", CyberGeo.chipText("Central", 134))
        assertEquals("ALEXANDERPLAT…  00:05", CyberGeo.chipText("Alexanderplatz Bahnhof", 5))
    }

    @Test fun `a pillar grows with tilt from nothing flat to full at 22 degrees`() {
        assertEquals(0.0, CyberGeo.pillarGrow(0.0), 0.0)
        assertEquals(0.0, CyberGeo.pillarGrow(8.0), 0.0)
        assertEquals(1.0, CyberGeo.pillarGrow(22.0), 0.0)
        assertEquals(1.0, CyberGeo.pillarGrow(60.0), 0.0)
        assertEquals(0.5, CyberGeo.pillarGrow(15.0), 1e-9)
    }

    @Test fun `the grid thins out as the map zooms out and rails cover the corridor`() {
        assertEquals(25.0, CyberGeo.gridStepM(1.2), 0.0)
        assertEquals(50.0, CyberGeo.gridStepM(2.4), 0.0)
        assertEquals(100.0, CyberGeo.gridStepM(5.0), 0.0)
        assertEquals(0.0, CyberGeo.gridStepM(9.0), 0.0)
        val r25 = CyberGeo.railOffsets(25.0)
        assertEquals(11, r25.size)
        assertEquals(-120.0, r25.first(), 0.0)
        assertEquals(120.0, r25.last(), 0.0)
        assertEquals(0.0, r25[5], 0.0)
        assertEquals(7, CyberGeo.railOffsets(50.0).size)
        assertEquals(5, CyberGeo.railOffsets(100.0).size)
        val r40 = CyberGeo.railOffsets(40.0) // 3 x 40 lands on the edge: no duplicate
        assertEquals(7, r40.size)
        for (i in 1 until r40.size) assertTrue(r40[i] > r40[i - 1])
    }

    @Test fun `the chase camera approaches by the shorter way and never overshoots`() {
        assertEquals(0.0, CyberGeo.approach(0.0, 500.0), 0.0)
        assertTrue(CyberGeo.approach(16.0, 650.0) in 0.02..0.03)
        assertTrue(CyberGeo.approach(5000.0, 500.0) > 0.999)
        var v = 0.0
        for (i in 0 until 120) { v = CyberGeo.smooth(v, 55.0, 16.0, CyberGeo.TAU_TILT_MS); assertTrue(v <= 55.0) }
        assertEquals(55.0, v, 5.0)
        val a = CyberGeo.smoothAngle(350.0, 10.0, 200.0, 650.0)
        assertTrue("through north, not the long way round: $a", a > 350.0 || a < 10.0)
        assertEquals(1.0, CyberGeo.smoothAngle(359.0, 1.0, 1e9, 1.0), 1e-6)
        assertEquals(90.0, CyberGeo.smoothAngle(10.0, 90.0, 1e9, 1.0), 1e-6)
        assertEquals(55.0, CyberGeo.CHASE_TILT_DEG, 0.0)
    }

    @Test fun `the chase center is ahead of the vehicle along its heading`() {
        val o = DoubleArray(2)
        CyberGeo.chaseCenter(38.5, -121.7, 0.0, 100.0, o)
        assertEquals(100.0, (o[0] - 38.5) * degM, 0.01)
        assertEquals(0.0, (o[1] + 121.7) * degM, 0.01)
        CyberGeo.chaseCenter(38.5, -121.7, 90.0, 100.0, o)
        assertEquals(0.0, (o[0] - 38.5) * degM, 0.01)
        assertEquals(100.0, (o[1] + 121.7) * degM * Math.cos(Math.toRadians(38.5)), 0.05)
        CyberGeo.chaseCenter(38.5, -121.7, 225.0, 100.0, o)
        assertTrue(o[0] < 38.5 && o[1] < -121.7)
    }

    @Test fun `speed is smoothed and capped`() {
        assertEquals(10.0, CyberGeo.speedMps(Double.NaN, 0.0, 0.0, 0.0, 10.0 / degM, 1000), 0.01)
        assertEquals(15.0, CyberGeo.speedMps(10.0, 0.0, 0.0, 0.0, 20.0 / degM, 1000), 0.01)
        assertEquals(90.0, CyberGeo.speedMps(Double.NaN, 0.0, 0.0, 0.0, 5000.0 / degM, 1000), 0.0)
        assertEquals(0.0, CyberGeo.speedMps(Double.NaN, 0.0, 0.0, 0.0, 0.0, 0), 0.0)
        assertTrue(CyberGeo.sameAngle(359.0, 1.0, 3.0))
        assertFalse(CyberGeo.sameAngle(10.0, 90.0, 3.0))
        assertEquals(90.0, CyberGeo.bearingOf(1.0, 0.0), 1e-9)
        assertEquals(270.0, CyberGeo.bearingOf(-1.0, 0.0), 1e-9)
    }
}
