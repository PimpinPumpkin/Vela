package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dead-reckoned speed through a GPS outage. A 96 s outage at about 16 mph (7.2 m/s): decaying
 * from the first second, the estimate covered about 340 m and showed 3 mph at the end while the
 * car really drove about 800 m, so guidance ran a quarter mile behind. The hold test fails
 * against the old every-tick decay.
 */
class DeadReckonSpeedTest {
    private fun run(v0: Double, outageS: Int): Pair<Double, Double> {
        var v = v0; var dist = 0.0
        // The loop starts reckoning DR_START_MS into the outage and ticks once a second.
        var t = (MapViewModel.DR_START_MS / 1000).toInt() + 1
        while (t <= outageS) { v = deadReckonSpeed(v, 1.0, t * 1000L); dist += v; t++ }
        return v to dist
    }

    @Test fun speedIsHeldThroughTheFirstHalfMinute() {
        val (v, _) = run(7.2, 30)
        assertEquals(7.2, v, 1e-9)
    }

    @Test fun decaysAfterTheHold() {
        val (v, _) = run(7.2, 120)
        assertTrue("still decays so a wrong guess stays bounded, got $v", v < 7.2 * 0.5)
    }

    @Test fun aMinuteAndAHalfOutageNoLongerFallsFarBehind() {
        // The same 96 s outage under the old rule: decay on every tick from the first one.
        var v = 7.2; var old = 0.0
        for (t in (MapViewModel.DR_START_MS / 1000).toInt() + 1..96) { v *= kotlin.math.exp(-1.0 / MapViewModel.DR_DECAY_S); old += v }
        val (_, dist) = run(7.2, 96)
        assertTrue("old $old m, now $dist m", dist > old * 1.3)
    }
}
