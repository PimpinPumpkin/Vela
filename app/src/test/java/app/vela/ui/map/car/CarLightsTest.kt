package app.vela.ui.map.car

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the brake lamps are lit. */
class CarLightsTest {
    private fun run(d: BrakeDetector, speeds: List<Double>, stepMs: Long = 50, startMs: Long = 0): List<Boolean> =
        speeds.mapIndexed { i, v -> d.update(v, startMs + i * stepMs) }

    @Test fun cruisingKeepsTheBrakeLightsOff() {
        val out = run(BrakeDetector(), List(100) { 14.0 + 0.05 * kotlin.math.sin(it / 3.0) })
        assertFalse(out.any { it })
    }

    @Test fun aRealStopLightsThemAndTheyStayOnWhileStopped() {
        // 14 m/s down to 0 at 3 m/s2, then standing still.
        val decel = List(94) { (14.0 - 3.0 * it * 0.05).coerceAtLeast(0.0) }
        val out = run(BrakeDetector(), List(20) { 14.0 } + decel + List(40) { 0.0 })
        assertFalse(out.take(20).any { it })
        assertTrue(out[40])
        assertTrue(out.last())
    }

    @Test fun aStopFrom72KmhLightsThemOnTheFirstDecelFix() {
        // One fix a second while the nav ticker feeds the detector every frame: each speed holds for 20 frames.
        val cruise = List(20) { 20.0 }
        val decel = listOf(17.0, 14.0, 11.0, 8.0, 5.0, 2.0, 0.0).flatMap { v -> List(20) { v } }
        val out = run(BrakeDetector(), cruise + decel + List(40) { 0.0 }, stepMs = 50)
        assertFalse(out.take(20).any { it })
        assertTrue(out[21])
        assertTrue(out.last())
    }

    @Test fun aStopFrom40KmhLightsThemFastAndHoldsPastTheStop() {
        // Lit within half a second of the braking, and still lit well past the stop.
        val cruise = List(20) { 11.1 }
        val decel = listOf(8.1, 5.1, 2.1, 0.0).flatMap { v -> List(20) { v } }
        val out = run(BrakeDetector(), cruise + decel + List(40) { 0.0 }, stepMs = 50)
        assertFalse(out.take(20).any { it })
        assertTrue(out.slice(20..30).any { it })
        assertTrue(out.last())
    }

    @Test fun creepingBelowWalkingSpeedNeverLightsThem() {
        // Parking creep and GPS wobble must not flash the brake lamps.
        val out = run(BrakeDetector(), List(200) { 0.4 + 0.3 * kotlin.math.sin(it / 5.0) }, stepMs = 50)
        assertFalse(out.any { it })
    }

    @Test fun pullingAwayTurnsThemOffAfterTheMinimumOnTime() {
        val d = BrakeDetector()
        val stop = List(40) { (10.0 - 4.0 * it * 0.05).coerceAtLeast(0.0) } + List(20) { 0.0 }
        val go = List(60) { 0.5 + 2.0 * it * 0.05 }
        val out = run(d, List(20) { 10.0 } + stop + go)
        assertTrue(out[79])
        assertFalse(out.last())
    }

    @Test fun parkedFromTheStartIsNotBraking() {
        assertFalse(run(BrakeDetector(), List(40) { 0.0 }).any { it })
    }
}
