package app.vela.ui.map.car

import org.junit.Assert.assertTrue
import org.junit.Test

class CarMotionTest {
    /** Braking at 3 m/s2 with one speed a second: a per-frame derivative would nod the nose once a second. */
    @Test fun brakingOnAStaircaseDoesNotNod() {
        CarDynamics.reset()
        val pitches = ArrayList<Float>()
        var t = 0L
        while (t <= 6000L) {
            val step = t / 1000L
            CarDynamics.speedMps = (20.0 - 3.0 * step).coerceAtLeast(0.0)
            val a = CarDynamics.poll(t, 0.32f, 2.5f)
            if (t in 2500L..5000L) pitches += a.pitch
            t += 16L
        }
        val swingDeg = Math.toDegrees((pitches.maxOrNull()!! - pitches.minOrNull()!!).toDouble())
        assertTrue("pitch swing $swingDeg deg", swingDeg < 0.15)
        // The nose dips (front down = negative pitch).
        assertTrue(pitches.all { it < 0f })
        CarDynamics.reset()
    }

    /** 20 m/s, no frames for 4 s in the background, back at a stand: the nose stays level. */
    @Test fun aPauseDoesNotPitchTheParkedCarOnResume() {
        CarDynamics.reset()
        var t = 0L
        CarDynamics.speedMps = 20.0
        while (t <= 3000L) { CarDynamics.poll(t, 0.32f, 2.5f); t += 16L }
        t += 4000L
        CarDynamics.speedMps = 0.0
        var maxPitch = 0f
        for (k in 0 until 80) {
            val a = CarDynamics.poll(t, 0.32f, 2.5f)
            maxPitch = maxOf(maxPitch, Math.abs(a.pitch))
            t += 16L
        }
        assertTrue("pitch $maxPitch", maxPitch < 0.002f)
        CarDynamics.reset()
    }
}
