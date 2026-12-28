package app.vela.ui

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Continuous vehicle motion: eased catch-up, implausible fixes, the Follow glide. Davis, California. */
class VehicleMotionTest {

    private val degM = 6_371_000.0 * Math.PI / 180.0

    @Test fun `a small jump keeps the two second floor and a big one takes longer`() {
        assertEquals(2.0, VehicleMotion.decayS(-5.0, 8.0), 1e-9)
        assertEquals(1.5 * 150.0 / VehicleMotion.MAX_CATCHUP_MPS, VehicleMotion.decayS(-150.0, 8.0), 1e-9)
        assertEquals(1.5 * 5000.0 / VehicleMotion.MAX_CATCHUP_MPS, VehicleMotion.decayS(-5000.0, 8.0), 1e-9)
    }

    @Test fun `a vehicle drawn ahead slows down instead of reversing`() {
        // 60 m ahead of the new estimate, driving 6 m/s: the correction takes at least 1.5 * 60 / 6 s, so its peak (1.5 * 60 / d) stays at the driving speed.
        val d = VehicleMotion.decayS(60.0, 6.0)
        assertTrue(1.5 * 60.0 / d <= 6.0 + 1e-9)
    }

    @Test fun `the eased correction starts whole, ends at zero and never speeds past its cap`() {
        val jump = -200.0
        val d = VehicleMotion.decayS(jump, 10.0)
        assertEquals(jump, VehicleMotion.eased(jump, 0.0, d), 1e-9)
        assertEquals(0.0, VehicleMotion.eased(jump, d, d), 1e-9)
        assertEquals(0.0, VehicleMotion.eased(jump, d + 5, d), 1e-9)
        var maxRate = 0.0
        var prev = VehicleMotion.eased(jump, 0.0, d)
        var t = 0.05
        while (t <= d) {
            val v = VehicleMotion.eased(jump, t, d)
            maxRate = Math.max(maxRate, Math.abs(v - prev) / 0.05)
            prev = v; t += 0.05
        }
        assertTrue("catch-up speed $maxRate", maxRate <= VehicleMotion.MAX_CATCHUP_MPS * 1.02)
    }

    @Test fun `a fix that implies over 130 kmh is refused twice then taken`() {
        assertTrue(VehicleMotion.implausible(1_500.0, 30L, 0))
        assertTrue(VehicleMotion.implausible(1_500.0, 30L, 1))
        assertFalse(VehicleMotion.implausible(1_500.0, 30L, 2))
        assertFalse(VehicleMotion.implausible(300.0, 30L, 0)) // 10 m/s
        assertFalse(VehicleMotion.implausible(1_500.0, 120L, 0)) // a long gap is believable (12.5 m/s)
        assertFalse(VehicleMotion.implausible(1_500.0, 0L, 0))
    }

    @Test fun `a reset vehicle starts at the speed its fix carries`() {
        assertEquals(7.5, VehicleMotion.initialSpeed(7.5), 1e-9)
        assertEquals(0.0, VehicleMotion.initialSpeed(Double.NaN), 1e-9)
        assertEquals(0.0, VehicleMotion.initialSpeed(-3.0), 1e-9)
        assertEquals(VehicleTrack.MAX_SPEED_MPS, VehicleMotion.initialSpeed(300.0), 1e-9)
    }

    @Test fun `the Follow glide moves a kilometer in small steps`() {
        val dur = VehicleMotion.followEaseMs(1_000.0)
        assertTrue(dur >= 800.0 && dur <= 1_600.0)
        assertEquals(0.0, VehicleMotion.followShare(0.0, dur), 1e-9)
        assertEquals(1.0, VehicleMotion.followShare(dur, dur), 1e-9)
        var prev = 0.0
        var worst = 0.0
        var t = 50.0 // the vehicle loop's 20 frames a second
        while (t <= dur + 50.0) {
            val s = VehicleMotion.followShare(t, dur)
            worst = Math.max(worst, (s - prev) * 1_000.0)
            prev = s; t += 50.0
        }
        assertTrue("worst step $worst m", worst < 60.0) // under 20 px at zoom 15 (3 m per pixel)
    }

    @Test fun `a camera step is capped in pixels`() {
        assertEquals(60.0, VehicleMotion.capStep(1_000.0, 1.0), 1e-9)
        assertEquals(12.0, VehicleMotion.capStep(12.0, 1.0), 1e-9)
        assertEquals(240.0, VehicleMotion.capStep(1_000.0, 4.0), 1e-9)
    }

    // ---- The model, end to end ----

    private fun shape(): Triple<List<LatLng>, DoubleArray, Double> {
        val pts = listOf(LatLng(38.5449, -121.80), LatLng(38.5449, -121.73))
        val (cum, total) = VehicleTrack.trackLengths(pts)
        return Triple(pts, cum.toDoubleArray(), total)
    }

    private fun lngAt(m: Double) = -121.80 + m / (degM * Math.cos(Math.toRadians(38.5449)))

    private fun withFeed(block: (LiveVehicles.Feed) -> Unit) {
        val feed = LiveVehicles.Feed("davis-motion", 38.3, -122.0, 38.9, -121.2, "", "")
        LiveVehicles.glides.clear()
        val (pts, cum, total) = shape()
        LiveVehicles.indexes[feed.id] = mapOf("t1" to LiveVehicles.TripInfo("5", 3, "Davis", "s1"))
        LiveVehicles.shapeIndexes[feed.id] = mapOf("s1" to LiveVehicles.ShapeTrack(pts, cum, total))
        try { block(feed) } finally {
            LiveVehicles.glides.clear()
            LiveVehicles.indexes.remove(feed.id)
            LiveVehicles.shapeIndexes.remove(feed.id)
        }
    }

    private fun fix(m: Double, ts: Long, speed: Double = Double.NaN) =
        LiveVehicles.Fix("v1", "t1", "5", 38.5449, lngAt(m), ts, speed)

    /** Drawn meters along the shape at [elapsedMs] (wall time is 1000 s + elapsed). */
    private fun drawnM(g: LiveVehicles.Glide, elapsedMs: Long): Double =
        LiveVehicles.predictedAlong(g, elapsedMs, 1000.0 + elapsedMs / 1000.0)

    @Test fun `a vehicle that stood still then catches up never moves faster than a bus plus the cap`() = withFeed { feed ->
        // First fix: it stands there (no speed). The second fix, 20 s later in fix time, is 300 m on and 10 s old when it arrives.
        LiveVehicles.acceptInto(feed, listOf(fix(1_000.0, 1000L)), 1000L, 10_000L, 1010.0)
        LiveVehicles.acceptInto(feed, listOf(fix(1_300.0, 1020L)), 1020L, 30_000L, 1030.0)
        val g = LiveVehicles.glides.getValue("v1")
        val speed = g.predSpeed
        assertEquals(15.0, speed, 0.5)
        var prev = drawnM(g, 30_000L)
        var maxRate = 0.0
        var maxStep = 0.0
        var t = 30_050L
        while (t <= 130_000L) {
            val d = drawnM(g, t)
            maxStep = Math.max(maxStep, d - prev)
            maxRate = Math.max(maxRate, (d - prev) / 0.05)
            assertTrue("never backwards at $t", d >= prev - 1e-6)
            prev = d; t += 50L
        }
        // 450 m behind the truth: 15 m/s plus at most the catch-up cap and its smoothstep peak, never the old 150 m/s in two seconds.
        assertTrue("max speed $maxRate", maxRate <= speed + VehicleMotion.MAX_DECAY_S / 2 + 1.0)
        assertTrue("max speed $maxRate", maxRate < 40.0)
        // Catching up never draws it above 80 km/h (its own 15 m/s is under that).
        assertTrue("max speed $maxRate", maxRate <= VehicleMotion.CATCHUP_TOP_MPS + 0.5)
        assertTrue("max step $maxStep", maxStep < 2.0)
        // It ends up where the model says it should be.
        // (The catch-up runs at most 7.2 m/s over its 15 m/s, so 450 m takes about 94 s: read it at 100 s.)
        val end = drawnM(g, 130_000L)
        assertEquals(1_300.0 + speed * (1130.0 - 1020.0).coerceAtMost(VehicleTrack.PREDICT_CAP_S), end, 5.0)
    }

    @Test fun `a fix that carries a speed starts the vehicle moving at once`() = withFeed { feed ->
        LiveVehicles.acceptInto(feed, listOf(fix(1_000.0, 1000L, speed = 8.0)), 1000L, 10_000L, 1010.0)
        val g = LiveVehicles.glides.getValue("v1")
        assertEquals(8.0, g.predSpeed, 1e-9)
        assertEquals(1_000.0 + 8.0 * 10.0, drawnM(g, 10_000L), 1.0)
    }

    @Test fun `a glitch fix over 130 kmh is ignored and the next real one is taken`() = withFeed { feed ->
        LiveVehicles.acceptInto(feed, listOf(fix(1_000.0, 1000L)), 1000L, 10_000L, 1010.0)
        LiveVehicles.acceptInto(feed, listOf(fix(1_300.0, 1030L)), 1030L, 40_000L, 1040.0)
        val g = LiveVehicles.glides.getValue("v1")
        val before = drawnM(g, 40_000L)
        val speed = g.predSpeed
        // 1.8 km further in 30 s: 60 m/s.
        LiveVehicles.acceptInto(feed, listOf(fix(3_100.0, 1060L)), 1060L, 70_000L, 1070.0)
        assertEquals(1, g.rejects)
        assertEquals(speed, g.predSpeed, 1e-9)
        assertEquals(1030L, g.predT1)
        // The drawn motion carries on exactly as the model without the glitch.
        val expected = g.predD1 + speed * 40.0 + VehicleMotion.eased(g.correctionM, 30.0, g.correctionDecayS)
        assertEquals(expected, drawnM(g, 70_000L), 1.0)
        assertTrue(drawnM(g, 70_000L) > before)
        // A real fix on the predicted track is taken and clears the count.
        LiveVehicles.acceptInto(feed, listOf(fix(1_300.0 + speed * 60.0, 1090L)), 1090L, 100_000L, 1100.0)
        assertEquals(0, g.rejects)
        assertEquals(1090L, g.predT1)
    }

    @Test fun `parseVehicles reads the speed of a position`() {
        fun tag(f: Int, w: Int) = ((f shl 3) or w).toByte()
        fun f32(v: Float): ByteArray { val b = java.lang.Float.floatToIntBits(v); return byteArrayOf(b.toByte(), (b shr 8).toByte(), (b shr 16).toByte(), (b shr 24).toByte()) }
        val pos = byteArrayOf(tag(1, 5)) + f32(38.5449f) + byteArrayOf(tag(2, 5)) + f32(-121.7405f) + byteArrayOf(tag(5, 5)) + f32(6.5f)
        val veh = byteArrayOf(tag(2, 2), pos.size.toByte()) + pos
        val ent = byteArrayOf(tag(1, 2), 2, 'e'.code.toByte(), '1'.code.toByte(), tag(4, 2), veh.size.toByte()) + veh
        val feed = byteArrayOf(tag(2, 2), ent.size.toByte()) + ent
        val (_, fixes) = VehicleFeedReader.parseVehicles(feed)
        assertEquals(1, fixes.size)
        assertEquals(6.5, fixes[0].speed, 1e-6)
    }

    private operator fun ByteArray.plus(o: ByteArray): ByteArray { val r = ByteArray(size + o.size); System.arraycopy(this, 0, r, 0, size); System.arraycopy(o, 0, r, size, o.size); return r }
}
