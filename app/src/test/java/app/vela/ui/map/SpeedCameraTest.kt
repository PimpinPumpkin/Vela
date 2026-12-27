package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Speed-sensitive navigation camera (SPEC 4.7f): curves, springs, maneuver fade, spike immunity. */
class SpeedCameraTest {
    private fun eased(kmh: Double): Double {
        val t = ((kmh - 40.0) / 70.0).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }

    @Test fun `speed alone moves neither zoom, pitch nor anchor`() {
        for (kmh in listOf(0.0, 30.0, 39.9)) {
            val (z, p, a) = speedCamTargets(kmh)
            assertEquals(0.0, z, 1e-9); assertEquals(0.0, p, 1e-9); assertEquals(0.0, a, 1e-9)
        }
        for (kmh in listOf(110.0, 130.0)) {
            val (z, p, a) = speedCamTargets(kmh)
            assertEquals(0.0, z, 1e-9); assertEquals(SpeedCam.MAX_PITCH_DEG, p, 1e-9); assertEquals(SpeedCam.ANCHOR_FRAC, a, 1e-9)
        }
    }

    @Test fun `partial feel at 60 and 90 kmh`() {
        val (z60, p60, a60) = speedCamTargets(60.0)
        assertEquals(0.0, z60, 1e-9)
        assertEquals(SpeedCam.MAX_PITCH_DEG * eased(60.0), p60, 1e-9)
        assertEquals(SpeedCam.ANCHOR_FRAC * eased(60.0), a60, 1e-9)
        val (z90, _, _) = speedCamTargets(90.0)
        assertEquals(0.0, z90, 1e-9)
    }

    private fun drive(seconds: Double, v: (Double) -> Double, distM: Double = Double.NaN): SpeedCamera {
        val c = SpeedCamera()
        var t = 0L
        val dt = 1.0 / 60.0
        var elapsed = 0.0
        while (elapsed < seconds) {
            c.step(dt.toFloat(), t, v(elapsed), distM, 0, 2000, true)
            t += 16; elapsed += dt
        }
        return c
    }

    @Test fun `springs honor the rate caps every 16ms frame and converge without overshoot`() {
        val c = SpeedCamera()
        var t = 0L
        var prevZ = 0.0; var prevP = 0.0
        repeat(2400) { // 40 s at a jump to 110 kmh
            val o = c.step((1.0 / 60.0).toFloat(), t, 110.0 / 3.6, Double.NaN, 0, 2000, true)
            assertTrue("zoom step ${o.zoomDelta - prevZ}", abs(o.zoomDelta - prevZ) <= 0.3 / 60.0 + 1e-9)
            assertTrue("pitch step ${o.pitchDelta - prevP}", abs(o.pitchDelta - prevP) <= 3.0 / 60.0 + 1e-9)
            assertTrue("zoom overshoot ${o.zoomDelta}", abs(o.zoomDelta) <= 1e-9)
            assertTrue("pitch overshoot ${o.pitchDelta}", o.pitchDelta >= -1e-9 && o.pitchDelta <= SpeedCam.MAX_PITCH_DEG + 1e-9)
            prevZ = o.zoomDelta; prevP = o.pitchDelta
            t += 16
        }
        assertEquals(0.0, prevZ, 1e-9)
        assertEquals(SpeedCam.MAX_PITCH_DEG, prevP, 0.15)
    }

    @Test fun `maneuver fade is 0 at the junction and 1 past the 300m or 20s mark`() {
        assertEquals(0.0, speedCamFade(0.0, 25.0), 1e-9)
        assertEquals(1.0, speedCamFade(300.0, 5.0), 1e-9) // slow: 300 m zone
        assertEquals(0.5, speedCamFade(150.0, 5.0), 1e-9)
        assertEquals(1.0, speedCamFade(500.0, 25.0), 1e-9) // fast: 20 s zone
        assertEquals(0.5, speedCamFade(250.0, 25.0), 1e-9)
        assertEquals(1.0, speedCamFade(10_000.0, 30.0), 1e-9)
        assertEquals(1.0, speedCamFade(Double.NaN, 10.0), 1e-9)
    }

    @Test fun `fade returns over 3s after the maneuver passes`() {
        val c = SpeedCamera()
        var t = 0L
        fun step(dist: Double, idx: Int): Double {
            val o = c.step((1.0 / 60.0).toFloat(), t, 20.0, dist, idx, 2000, true)
            t += 16
            return o.fade
        }
        repeat(600) { step(10_000.0, 0) } // settle at full feel
        assertEquals(1.0, step(10_000.0, 0), 0.05)
        assertEquals(0.0, step(10_000.0, 1), 1e-9) // step change restarts the fade
        repeat(90) { step(10_000.0, 1) } // 1.5 s
        val mid = step(10_000.0, 1)
        assertTrue("mid-recovery fade $mid", mid > 0.3 && mid < 0.7)
        repeat(120) { step(10_000.0, 1) } // past 3 s
        assertEquals(1.0, step(10_000.0, 1), 0.05)
    }

    @Test fun `a one-sample GPS spike to 150 kmh does not move the zoom`() {
        val c1 = SpeedCamera(); val c2 = SpeedCamera()
        var t = 0L
        repeat(240) { // 4 s of steady 72 kmh in both
            c1.step((1.0 / 60.0).toFloat(), t, 20.0, Double.NaN, 0, 2000, true)
            c2.step((1.0 / 60.0).toFloat(), t, 20.0, Double.NaN, 0, 2000, true)
            t += 16
        }
        val spiked = c1.step((1.0 / 60.0).toFloat(), t, 150.0 / 3.6, Double.NaN, 0, 2000, true)
        val clean = c2.step((1.0 / 60.0).toFloat(), t, 20.0, Double.NaN, 0, 2000, true)
        assertEquals(clean.zoomDelta, spiked.zoomDelta, 1e-9)
        assertEquals(clean.speedKmh, spiked.speedKmh, 1e-9)
    }

    @Test fun `lean answers hard accel and settles back within 1_5s`() {
        val c = SpeedCamera()
        var t = 0L
        var peak = 0.0
        var elapsed = 0.0
        val dt = 1.0 / 60.0
        while (elapsed < 5.0) { // ramp 10 to 25 m/s: hard accel
            val o = c.step(dt.toFloat(), t, 10.0 + elapsed * 3.0, Double.NaN, 0, 2000, true)
            peak = maxOf(peak, abs(o.leanPx))
            t += 16; elapsed += dt
        }
        assertTrue("lean peak $peak", peak > 10.0)
        var last = 0.0
        elapsed = 0.0
        while (elapsed < 2.0) { // then steady: it must settle
            last = c.step(dt.toFloat(), t, 25.0, Double.NaN, 0, 2000, true).leanPx
            t += 16; elapsed += dt
        }
        // 90 percent gone in 2 s after an instant step off full accel (0.2 percent of screen);
        // fully back under 2 px a second later.
        assertTrue("lean settling $last", abs(last) < 4.0)
        elapsed = 0.0
        while (elapsed < 1.0) {
            last = c.step(dt.toFloat(), t, 25.0, Double.NaN, 0, 2000, true).leanPx
            t += 16; elapsed += dt
        }
        assertTrue("lean settled $last", abs(last) < 2.0)
    }

    @Test fun `disabled output eases back to zero`() {
        val c = drive(30.0, { 110.0 / 3.6 })
        var t = 30_000L
        var o = c.step((1.0 / 60.0).toFloat(), t, 110.0 / 3.6, Double.NaN, 0, 2000, false)
        assertTrue(abs(o.zoomDelta) < 0.8)
        repeat(1200) {
            t += 16
            o = c.step((1.0 / 60.0).toFloat(), t, 110.0 / 3.6, Double.NaN, 0, 2000, false)
        }
        assertEquals(0.0, o.zoomDelta, 0.01)
        assertEquals(0.0, o.pitchDelta, 0.05)
        assertEquals(0.0, o.anchorDelta, 0.005)
    }

    @Test fun `braking lean is a few meters at street zoom, never hundreds (D36)`() {
        // S8+ (2960 px tall) braking near z18.3: full lean is 2 percent of the height, and the
        // camera spans about 0.045 m per physical pixel there.
        val leanPx = -SpeedCam.LEAN_FRAC * 2960
        val m = speedCamLeanMeters(leanPx, 0.045)
        assertEquals(leanPx * 0.045, m, 1e-9)
        // The old px / (m/px) form gave about -1300 m here and the car left the screen.
        assertTrue("lean $m m", abs(m) < 5.0)
        // Round trip: the ground offset is exactly the pixel lean at the camera's scale.
        assertEquals(leanPx, m / 0.045, 1e-9)
        // Zooming in (fewer meters per pixel) shrinks the offset, never grows it.
        assertTrue(abs(speedCamLeanMeters(leanPx, 0.045)) < abs(speedCamLeanMeters(leanPx, 0.25)))
        assertEquals(0.0, speedCamLeanMeters(leanPx, Double.NaN), 0.0)
        assertEquals(0.0, speedCamLeanMeters(leanPx, 0.0), 0.0)
    }

    @Test fun `a street holds its zoom at every speed and a freeway stands further out`() {
        // Posted 40 or 80: a street, however fast.
        for (v in listOf(0.0, 8.3, 16.7, 27.8)) assertEquals(17.3, driveBaseZoom(v, 40.0), 1e-9)
        assertEquals(17.3, driveBaseZoom(27.8, 80.0), 1e-9)
        // Posted 105: a freeway, also in slow traffic.
        assertEquals(16.0, driveBaseZoom(5.0, 105.0), 1e-9)
        assertEquals(15.79, driveBaseZoom(16.7, 105.0), 0.01)
        assertEquals(15.5, driveBaseZoom(35.0, 105.0), 1e-9)
        // No limit known: only a freeway speed stands further out.
        assertEquals(17.3, driveBaseZoom(22.0, null), 1e-9)
        assertEquals(15.5, driveBaseZoom(28.0, null), 1e-9)
    }

    @Test fun `a standing car is shown from further out and eases in as it rolls`() {
        assertEquals(0.35, driveStoppedZoomOut(0.0), 1e-9)
        assertEquals(0.175, driveStoppedZoomOut(1.5), 1e-9)
        assertEquals(0.0, driveStoppedZoomOut(3.0), 1e-9)
        assertEquals(0.0, driveStoppedZoomOut(30.0), 1e-9)
    }
}
