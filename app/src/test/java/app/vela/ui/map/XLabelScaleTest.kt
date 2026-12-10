package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sqrt

/** The cross-street bubbles' distance level from the drive camera's zoom ([XLabelScale]), fed every
 *  500 ms as the label loop feeds it. */
class XLabelScaleTest {
    @Test fun `the first call takes the nearest level`() {
        assertEquals(1.0, XLabelScale().current(15.5), 0.0)
        assertEquals(1.0, XLabelScale().current(17.7), 0.0)
        assertEquals(0.7, XLabelScale().current(17.8), 0.0)
        assertEquals(0.7, XLabelScale().current(18.2), 0.0)
        assertEquals(0.5, XLabelScale().current(18.3), 0.0)
        assertEquals(0.5, XLabelScale().current(20.0), 0.0)
    }

    @Test fun `a zoom inside the margin moves nothing however long it stays`() {
        val x = XLabelScale()
        x.current(17.5)
        for (i in 0..120) assertEquals(1.0, x.update(if (i % 2 == 0) 17.6 else 17.85, i * TICK_MS), 0.0)
        val y = XLabelScale()
        y.current(18.0)
        for (i in 0..120) assertEquals(0.7, y.update(if (i % 2 == 0) 17.65 else 18.35, i * TICK_MS), 0.0)
    }

    @Test fun `a swing past the margin shorter than the settle time moves nothing`() {
        val x = XLabelScale()
        x.current(17.5)
        var t = 0L
        repeat(10) {
            repeat(3) { assertEquals(1.0, x.update(18.1, t), 0.0); t += TICK_MS } // 1 s past
            assertEquals(1.0, x.update(17.7, t), 0.0); t += TICK_MS
        }
    }

    @Test fun `a sustained zoom-in reaches half within 2 s, and the way back settles too`() {
        val x = XLabelScale()
        x.current(17.5)
        var t = 0L
        while (x.update(18.5, t) != 0.5) {
            t += TICK_MS
            assertTrue("still not half $t ms after the zoom-in", t <= 2_000)
        }
        println("zoom 17.5 to 18.5 in one step: scale 0.5 after $t ms")
        val back = t
        while (x.update(17.5, t) != 1.0) {
            t += TICK_MS
            assertTrue("still not 1 ${t - back} ms after the zoom-out", t - back <= 2_000)
        }
    }

    @Test fun `braking to a stop goes to half in one move, within 2 s of the zoom getting there`() {
        // 11 m/s to a stop over 4 s, through the camera's speed ease: the zoom climbs from 17.5.
        val zooms = DoubleArray(40) { 0.0 }
        var eased = 11.0
        for (i in zooms.indices) {
            val t = i * DT
            val v = if (t < 4.0) 11.0 * (1 - t / 4.0) else 0.0
            eased += (v - eased) * (1 - exp(-DT / 0.6))
            zooms[i] = cameraZoom(eased)
        }
        val x = XLabelScale()
        val scales = ArrayList<Double>()
        scales.add(x.current(zooms[0]))
        for (i in 1 until zooms.size) scales.add(x.update(zooms[i], i * TICK_MS))
        val reachedAt = zooms.indexOfFirst { it >= 18.4 }
        val halfAt = scales.indexOfFirst { it == 0.5 }
        println("braking: zoom 18.4 at ${reachedAt * TICK_MS} ms, scale 0.5 at ${halfAt * TICK_MS} ms")
        assertTrue(reachedAt > 0)
        assertTrue(halfAt > 0 && (halfAt - reachedAt) * TICK_MS <= 2_000)
        assertEquals(listOf(1.0, 0.5), scales.distinct())
    }

    @Test fun `a town drive places the bubbles again a few times where the old rule did it many times`() {
        for (seed in 1L..5L) {
            val zooms = townDrive(seed)
            val beforeTurn = zooms.copyOfRange(0, (TURN_AT / DT).toInt())
            val old = oldReplacings(zooms)
            val new = newReplacings(zooms)
            println(
                "town drive seed $seed: zoom %.2f to %.2f before the turn, %.2f at the stop; ".format(beforeTurn.min(), beforeTurn.max(), zooms.max()) +
                    "placed again $old times by the old rule, $new times by the levels",
            )
            assertTrue("seed $seed: the old rule placed again only $old times", old >= 15)
            assertTrue("seed $seed: the levels placed again $new times", new <= 6)
        }
    }

    private companion object {
        const val DT = 0.5
        const val TICK_MS = 500L
        const val TURN_AT = 150.0

        /** The drive camera's speed zoom in `VelaMapView`: 18.5 at a stop, 15.8 at 30 m/s. */
        fun cameraZoom(speedMs: Double) = 18.5 - speedMs / 30.0 * (18.5 - 15.8)

        /** Four minutes of town driving as the camera zooms, every 500 ms. The cruise speed drifts
         *  from 12 m/s down to 4 and back over three minutes, with swings of about 1 m/s that last
         *  seconds, so the zoom rides between 17.3 and 18.2. At [TURN_AT] the car brakes to a stop
         *  for a turn over 4 s (zoom 18.5), waits 6 s and pulls away over 6 s. The speed goes
         *  through the camera's ease (0.6 s). */
        fun townDrive(seed: Long, seconds: Double = 240.0): DoubleArray {
            val rnd = java.util.Random(seed)
            val keep = exp(-DT / 2.5)
            var swing = 0.0
            var eased = 12.3
            return DoubleArray((seconds / DT).toInt()) { i ->
                val t = i * DT
                swing = keep * swing + sqrt(1 - keep * keep) * rnd.nextGaussian()
                val cruise = (8.3 + 4.0 * cos(2 * PI * t / 180.0) + swing).coerceIn(3.3, 13.3)
                val v = when {
                    t < TURN_AT -> cruise
                    t < TURN_AT + 4 -> cruise * (1 - (t - TURN_AT) / 4)
                    t < TURN_AT + 10 -> 0.0
                    t < TURN_AT + 16 -> cruise * (t - TURN_AT - 10) / 6
                    else -> cruise
                }
                eased += (v - eased) * (1 - exp(-DT / 0.6))
                cameraZoom(eased)
            }
        }

        /** The rule the levels replaced: the scale followed the zoom, 2^(17.5 - zoom) held to 0.5
         *  to 1, and the bubbles were placed again when it had moved 0.08 since the last placing.
         *  The moves its 400 m passes made are not counted. */
        fun oldReplacings(zooms: DoubleArray): Int {
            fun scale(z: Double) = Math.pow(2.0, 17.5 - z).coerceIn(0.5, 1.0)
            var placed = scale(zooms[0])
            var count = 0
            for (i in 1 until zooms.size) {
                val s = scale(zooms[i])
                if (abs(s - placed) >= 0.08) { placed = s; count++ }
            }
            return count
        }

        fun newReplacings(zooms: DoubleArray): Int {
            val x = XLabelScale()
            var placed = x.current(zooms[0])
            var count = 0
            for (i in 1 until zooms.size) {
                val s = x.update(zooms[i], i * TICK_MS)
                if (s != placed) { placed = s; count++ }
            }
            return count
        }
    }
}
