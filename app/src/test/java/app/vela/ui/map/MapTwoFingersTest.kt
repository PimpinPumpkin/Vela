package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln

/** The two-finger rules and glides against gestures recorded on a phone of density 1.75. */
class MapTwoFingersTest {
    private val density = 1.75

    @Test fun tapFollowsTheMeasuredCurve() {
        val at = doubleArrayOf(.09, .28, .56, .76, .83, .91, .95, .97, .99, 1.0)
        at.forEachIndexed { i, p -> assertEquals(p, TwoFingerMath.tapProgress((i + 1) / 10.0), 1e-9) }
        assertEquals(0.0, TwoFingerMath.tapProgress(0.0), 0.0)
        var last = 0.0
        for (i in 0..300) TwoFingerMath.tapProgress(i / 300.0).let { assertTrue("back at $i ms", it >= last - 1e-12); last = it }
        assertEquals(1.0, TwoFingerMath.tapProgress(1.5), 1e-9)
    }

    @Test fun aFastPinchGoesOnAsRecorded() {
        // Two fingers from 240 to 100 px radius in 100 ms: each at 1,400 px/s, 200 px apart at the release.
        val v = TwoFingerMath.zoomVelocity(200.0, 0.0, -2800.0, 0.0)
        assertEquals(-20.2, v, 0.05)
        val levels = TwoFingerMath.pinchLevels(v)
        assertEquals(-3.08, levels, 0.03) // -4.06 in all, -.98 of it under the fingers
        // The recorded move of 870 ms in tenths; the release is at about 110 ms.
        val recorded = doubleArrayOf(.34, .55, .72, .82, .90, .95, .98, .99, 1.0)
        recorded.forEachIndexed { i, p ->
            val done = (0.98 - levels * TwoFingerMath.pinchProgress(((i + 2) * 87.0 - 110.0) / TwoFingerMath.PINCH_MS)) / (0.98 - levels)
            assertEquals("tenth ${i + 2}", p, done, 0.06)
        }
    }

    @Test fun pinchGlideStartsSlowerThanTheFingersAndIsCapped() {
        val v = 6.0
        val first = TwoFingerMath.pinchLevels(v) * TwoFingerMath.pinchProgress(0.001) / (0.001 * TwoFingerMath.PINCH_MS / 1000)
        assertTrue("$first levels/s", first > 0 && first <= v)
        assertEquals(TwoFingerMath.PINCH_MAX_LEVELS, TwoFingerMath.pinchLevels(200.0), 0.0)
        assertEquals(-TwoFingerMath.PINCH_MAX_LEVELS, TwoFingerMath.pinchLevels(-200.0), 0.0)
    }

    @Test fun aHeldPinchHasNoMomentum() {
        assertEquals(0.0, TwoFingerMath.pinchLevels(0.0), 0.0)
        assertEquals(0.0, TwoFingerMath.pinchLevels(-0.9), 0.0)
        assertEquals(0.0, TwoFingerMath.zoomVelocity(0.0, 0.0, 500.0, 0.0), 0.0)
    }

    @Test fun zoomVelocityCountsOnlyTheSpread() {
        assertEquals(0.0, TwoFingerMath.zoomVelocity(300.0, 0.0, 0.0, 900.0), 1e-9) // a twist
        val slanted = TwoFingerMath.zoomVelocity(300.0, 400.0, 600.0, 800.0) // spreading at 1,000 px/s, 500 px apart
        assertEquals(1000.0 / hypot(300.0, 400.0) / ln(2.0), slanted, 1e-9)
    }

    @Test fun theLastFingerOfAPinchDoesNotThrowTheMap() {
        assertFalse(TwoFingerMath.flingAllowed(twoFingerGesture = true, sinceLiftMs = 20))
        assertTrue(TwoFingerMath.flingAllowed(twoFingerGesture = true, sinceLiftMs = 300))
        assertTrue(TwoFingerMath.flingAllowed(twoFingerGesture = false, sinceLiftMs = 0))
    }

    private class Row(val name: String, val ms: Int, val levels: Double, val degrees: Double, val following: Boolean = false, val at: (Double) -> DoubleArray)

    /** Two fingers: radius [r0] to [r1] px, twisted by [turn] degrees, the middle moved by [dx], [dy], over the shares [spread] and [twist] of the time. */
    private fun pair(r0: Double, r1: Double, turn: Double, dx: Double = 0.0, dy: Double = 0.0, spread: ClosedRange<Double> = 0.0..1.0, twist: ClosedRange<Double> = 0.0..1.0): (Double) -> DoubleArray = { u ->
        fun part(r: ClosedRange<Double>) = ((u - r.start) / (r.endInclusive - r.start)).coerceIn(0.0, 1.0)
        val r = r0 + (r1 - r0) * part(spread)
        val a = 0.5 + Math.toRadians(turn * part(twist))
        doubleArrayOf(dx * u + r * Math.cos(a), dy * u + r * Math.sin(a), dx * u - r * Math.cos(a), dy * u - r * Math.sin(a))
    }

    /** Finger paths, and the zoom levels and degrees the map shall end at. */
    private val rows = listOf(
        Row("twist 14", 500, 0.0, 0.0, at = pair(150.0, 150.0, 14.0)),
        Row("twist 20", 500, 0.0, 14.8, at = pair(150.0, 150.0, 20.0)),
        Row("twist 30", 500, 0.0, 24.7, at = pair(150.0, 150.0, 30.0)),
        Row("one finger round the other", 700, 0.0, 34.6) { u -> Math.toRadians(40 * u - 60).let { doubleArrayOf(240.0, 900.0, 240 + 200 * Math.cos(it), 900 + 200 * Math.sin(it)) } },
        Row("spread 1.3 times", 600, 0.0, 0.0, at = pair(130.0, 169.0, 0.0)),
        Row("spread, twist 5", 600, 1.01, 0.0, at = pair(100.0, 230.0, 5.0)),
        Row("spread, twist 20", 600, 1.02, 0.0, at = pair(100.0, 230.0, 20.0)),
        Row("spread, twist 40", 600, 1.03, 0.0, at = pair(100.0, 230.0, 40.0)),
        Row("spread, twist 50", 600, 0.0, 43.3, at = pair(100.0, 230.0, 50.0)),
        Row("spread, twist 50, slow", 1500, 0.0, 45.3, at = pair(100.0, 230.0, 50.0)),
        Row("spread, twist 50, flick", 150, 0.0, 41.7, at = pair(100.0, 230.0, 50.0)),
        Row("close, twist 50", 600, 0.0, 43.5, at = pair(230.0, 100.0, 50.0)),
        Row("zoom, then twist 50", 900, 1.0, 0.0, at = pair(100.0, 230.0, 50.0, spread = 0.0..0.4, twist = 0.4..1.0)),
        Row("twist 50, then zoom", 900, 0.77, 43.5, at = pair(110.0, 230.0, 50.0, spread = 0.4..1.0, twist = 0.0..0.4)),
        Row("twist 45 and drag", 600, 0.0, 28.3, at = pair(150.0, 150.0, 45.0, dx = 60.0, dy = 160.0)),
        Row("spread 100 to 220, 200 down", 700, 0.0, 0.0, at = pair(100.0, 220.0, 0.0, dy = 200.0)),
        Row("spread 60 to 260, 200 down", 700, 0.0, 0.0, at = pair(60.0, 260.0, 0.0, dy = 200.0)),
        Row("spread 100 to 220, 180 sideways", 700, 0.93, 0.0, at = pair(100.0, 220.0, 0.0, dx = 180.0)),
        Row("spread while twisting 40", 840, 0.32, 34.4, at = pair(100.0, 230.0, 40.0, spread = 240 / 840.0..1.0, twist = 0.0..600 / 840.0)),
        Row("spread 1.3 times, flick", 150, 0.21, 0.0, at = pair(130.0, 169.0, 0.0)),
        Row("spread, slow", 1500, 1.02, 0.0, at = pair(100.0, 230.0, 0.0)),
        Row("spread, following", 600, 0.88, 0.0, following = true, at = pair(100.0, 230.0, 0.0)),
        Row("twist 20, following", 600, 0.0, 15.3, following = true, at = pair(150.0, 150.0, 20.0)),
        Row("twist 14, following", 600, 0.0, 7.4, following = true, at = pair(150.0, 150.0, 14.0)),
        Row("spread, twist 30, following", 600, 0.88, 0.0, following = true, at = pair(100.0, 230.0, 30.0)),
        Row("spread, twist 45, following", 600, 0.89, 5.7, following = true, at = pair(100.0, 230.0, 45.0)),
        Row("one finger pinches", 600, 1.06, 0.0) { u -> doubleArrayOf(250.0, 900.0, 360 + 140 * u, 740 - 220 * u) },
    )

    /** Levels and degrees the map gets, 120 events a second, each time stamp off by [off] ms. */
    private fun play(row: Row, off: IntArray): Pair<Double, Double> {
        val two = TwoFingers(density.toFloat())
        two.following = row.following
        val n = row.ms * 120 / 1000
        var last = row.at(0.0)
        two.down(last[0].toFloat(), last[1].toFloat(), last[2].toFloat(), last[3].toFloat(), 1000)
        var levels = 0.0
        var degrees = 0.0
        for (i in 1..n) {
            val f = row.at(i.toDouble() / n)
            val x = last[2] - last[0]
            val y = last[3] - last[1]
            val dx = f[2] - f[0]
            val dy = f[3] - f[1]
            if (two.zooming) levels += ln(hypot(dx, dy) / hypot(x, y)) / ln(2.0)
            if (two.turning) degrees += Math.toDegrees(Math.atan2(x * dy - y * dx, x * dx + y * dy))
            two.move(f[0].toFloat(), f[1].toFloat(), f[2].toFloat(), f[3].toFloat(), 1000L + i * 1000 / 120 + off[i % off.size])
            last = f
        }
        return levels to degrees
    }

    @Test fun twoFingersZoomOrTurnAsRecorded() {
        for (row in rows) {
            val (levels, degrees) = play(row, intArrayOf(0))
            assertEquals("${row.name}: zoom", row.levels, levels, 0.1 * row.levels + 1e-9)
            assertEquals("${row.name}: turn", row.degrees, degrees, if (row.degrees == 0.0) 1e-9 else maxOf(2.0, 0.1 * row.degrees)) // 2: the recorded takes differ by that much
        }
    }

    @Test fun theSamePathDoesTheSameWhateverTheEventTimes() {
        for (row in rows) assertEquals(row.name, play(row, intArrayOf(0)), play(row, intArrayOf(0, 3, -3, 2, -2, 3, 0, -3)))
    }

    @Test fun fingersThatMoveUpTogetherTilt() {
        fun tilts(at: (Double) -> DoubleArray, up: Double): Boolean {
            val two = TwoFingers(density.toFloat())
            val a = at(0.0).map { it.toFloat() }
            val u = 20 * density / up // MapLibre asks after 20 dp
            val b = at(u).map { it.toFloat() }
            two.down(a[0], a[1], a[2], a[3], 0)
            two.move(b[0], b[1], b[2], b[3], 100)
            return two.tilts(20 * density.toFloat()) && !two.zooming && !two.turning
        }
        assertTrue(tilts(pair(110.0, 110.0, 0.0, dy = -300.0), 300.0))
        assertTrue(tilts(pair(130.0, 170.0, 0.0, dy = 200.0), 200.0))
        assertFalse(tilts(pair(100.0, 220.0, 0.0, dy = 200.0), 200.0))
        assertFalse(tilts(pair(150.0, 150.0, 45.0, dx = 60.0, dy = 160.0), 160.0))
    }

    @Test fun aTiltTakesAsMuchFingerTravelAsRecorded() {
        // Pitch against finger travel, from a recording of 320 px up in 500 ms. The tilt starts after 20 dp and one event of 5 px.
        val recorded = mapOf(100 to 16.6, 150 to 28.8, 200 to 41.0, 250 to 53.2)
        for ((px, degrees) in recorded) assertEquals("$px px", degrees, (px - 20 * density - 5) * 0.1 * TwoFingerMath.tiltGain(density.toFloat()), 2.0)
        assertTrue(TwoFingerMath.tiltGain(3.5f) < TwoFingerMath.tiltGain(1.75f)) // the same way in dp on a denser screen
    }

    @Test fun withNorthLockedEverySpreadIsAZoom() {
        fun play(turn: Double): Pair<Boolean, Boolean> {
            val two = TwoFingers(density.toFloat()).apply { mayTurn = false }
            val path = pair(100.0, 230.0, turn)
            path(0.0).map { it.toFloat() }.let { (a, b, c, d) -> two.down(a, b, c, d, 0) }
            for (i in 1..72) path(i / 72.0).map { it.toFloat() }.let { (a, b, c, d) -> two.move(a, b, c, d, i * 600L / 72) }
            return two.zooming to two.turning
        }
        assertEquals(true to false, play(0.0))
        assertEquals(true to false, play(50.0))
    }
}
