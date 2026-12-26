package app.vela.core.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

class BingCameraJoinsTest {
    private val s = 256

    /** A made-up cube: a smooth sky, each pixel lit by the gain of the camera its direction belongs to. */
    private fun cube(gain: (x: Double, y: Double, z: Double) -> Double) = List(6) { f ->
        IntArray(s * s) { n ->
            val u = (n % s + 0.5) / s * 2 - 1
            val v = 1 - (n / s + 0.5) / s * 2
            val (x, y, z) = when (f) {
                0 -> Triple(u, v, 1.0)
                1 -> Triple(1.0, v, -u)
                2 -> Triple(-u, v, -1.0)
                3 -> Triple(-1.0, v, u)
                4 -> Triple(u, 1.0, -v)
                else -> Triple(u, -1.0, v)
            }
            val c = ((110 + 20 * y / sqrt(x * x + y * y + z * z)) * gain(x, y, z)).toInt()
            (255 shl 24) or (c shl 16) or (c shl 8) or c
        }
    }

    /** Six cameras, the top one's patch turned 1 degree and the side joins 1 degree off their places. */
    private fun cameras(x: Double, y: Double, z: Double): Double {
        val top = y > 0 && listOf(36, 108, 180, 252, 324).all {
            val a = Math.toRadians(it + 1.0)
            x / y * sin(a) + z / y * cos(a) < 0.83
        }
        if (top) return 1.3
        val side = floor(((Math.toDegrees(atan2(x, z)) - 1 + 720) % 360) / 72).toInt()
        return doubleArrayOf(1.0, 1.15, 0.97, 1.12, 0.9)[side]
    }

    private fun jump(faces: List<IntArray>, az: Double, el: Double, daz: Double, del: Double): Double {
        fun at(sign: Int): Int {
            val a = Math.toRadians(az + sign * daz)
            val e = Math.toRadians(el + sign * del)
            return BingStreetside.colorAt(faces, s, sin(a) * cos(e), sin(e), cos(a) * cos(e)) and 255
        }
        return abs(at(1) - at(-1)).toDouble() / max(1, at(-1))
    }

    /** The mean jump across the upright joins and across the patch's rim. */
    private fun jumps(faces: List<IntArray>): Pair<Double, Double> {
        val upright = (0 until 5).flatMap { k -> (-30..30 step 6).map { jump(faces, k * 72 + 1.0, it.toDouble(), 0.6, 0.0) } }
        val rim = listOf(36, 108, 180, 252, 324).map { axis ->
            jump(faces, axis + 1.0, Math.toDegrees(atan2(1.0, 0.83)), 0.0, 0.6)
        }
        return upright.average() to rim.average()
    }

    @Test
    fun theStepsBetweenTheCamerasAreTakenOut() {
        val faces = cube(::cameras)
        val before = jumps(faces)
        assertTrue("$before", before.first > 0.08 && before.second > 0.15)
        BingCameraJoins.even(faces)
        val after = jumps(faces)
        assertTrue("$after", after.first < 0.03 && after.second < 0.04)
    }

    @Test
    fun aPictureWithoutJoinsIsLeftAsItIs() {
        val faces = cube { _, _, _ -> 1.0 }
        val copy = faces.map { it.copyOf() }
        BingCameraJoins.even(faces)
        for (f in 0 until 6) assertArrayEquals(copy[f], faces[f])
    }
}
