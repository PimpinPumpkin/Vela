package app.vela.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The seam blend on faces painted from a smooth field with the same face frames as
 * [BingStreetsideTest]. The field is continuous across the cube, so the border table of [BingCubeBlend] (which
 * edge touches which, and which pairs run in opposite directions) must give near-identical pixels on
 * both sides of every border, and a per-face exposure error must shrink after [BingCubeBlend.equalize].
 */
class BingCubeBlendTest {
    private val s = 128

    private fun field(x: Double, y: Double, z: Double): Int {
        val n = sqrt(x * x + y * y + z * z)
        fun c(v: Double) = (((v / n + 1) / 2) * 200 + 28.5).toInt()
        return (255 shl 24) or (c(x) shl 16) or (c(y) shl 8) or c(z)
    }

    private fun paint(dir: (Double, Double) -> Triple<Double, Double, Double>): IntArray =
        IntArray(s * s) { i ->
            val u = ((i % s) + 0.5) / s * 2 - 1
            val v = 1 - ((i / s) + 0.5) / s * 2
            val (x, y, z) = dir(u, v)
            field(x, y, z)
        }

    private fun side(k: Int): IntArray {
        val th = k * PI / 2
        return paint { u, v -> Triple(u * cos(th) + sin(th), v, -u * sin(th) + cos(th)) }
    }

    private fun cube() = listOf(side(0), side(1), side(2), side(3), paint { u, v -> Triple(u, 1.0, -v) }, paint { u, v -> Triple(u, -1.0, v) })

    private fun scaled(img: IntArray, k: DoubleArray) = IntArray(img.size) {
        val c = img[it]
        (255 shl 24) or
            (minOf(255, (((c shr 16) and 255) * k[0]).toInt()) shl 16) or
            (minOf(255, (((c shr 8) and 255) * k[1]).toInt()) shl 8) or
            minOf(255, ((c and 255) * k[2]).toInt())
    }

    /** Mean absolute difference between the two outermost pixel rows of one border. */
    private fun borderDiff(px: List<IntArray>, b: BingCubeBlend.Border, flip: Boolean = b.flip): Double {
        var sum = 0.0
        for (t in 0 until s) {
            val a = px[b.fa][BingCubeBlend.index(s, b.ea, t, 0)]
            val c = px[b.fb][BingCubeBlend.index(s, b.eb, if (flip) s - 1 - t else t, 0)]
            for (sh in intArrayOf(16, 8, 0)) sum += abs(((a shr sh) and 255) - ((c shr sh) and 255))
        }
        return sum / (3.0 * s)
    }

    @Test
    fun borderTableMatchesTheFaceFrames() {
        val px = cube()
        assertEquals(12, BingCubeBlend.BORDERS.size)
        for (b in BingCubeBlend.BORDERS) {
            val right = borderDiff(px, b)
            val wrong = borderDiff(px, b, flip = !b.flip)
            assertTrue("border $b differs by $right", right < 3.0)
            assertTrue("border $b: the opposite direction must be clearly worse ($wrong)", wrong > right * 4)
        }
    }

    @Test
    fun equalizeShrinksAnExposureErrorBetweenFaces() {
        val src = cube()
        val gains = listOf(
            doubleArrayOf(1.0, 1.0, 1.0), doubleArrayOf(0.9, 0.92, 0.95), doubleArrayOf(1.08, 1.05, 1.0),
            doubleArrayOf(0.95, 1.0, 1.06), doubleArrayOf(1.1, 1.1, 1.1), doubleArrayOf(0.92, 0.95, 0.9),
        )
        val bad = src.mapIndexed { i, img -> scaled(img, gains[i]) }
        val before = BingCubeBlend.BORDERS.sumOf { borderDiff(bad, it) } / 12
        BingCubeBlend.equalize(bad)
        val after = BingCubeBlend.BORDERS.sumOf { borderDiff(bad, it) } / 12
        assertTrue("seam error $before -> $after", before > 8.0 && after < before * 0.35 && after < 4.0)
    }

    @Test
    fun anEvenCubeIsLeftAlmostAlone() {
        val src = cube()
        val fixed = cube()
        BingCubeBlend.equalize(fixed)
        var worst = 0
        for (f in 0 until 6) for (i in src[f].indices) {
            val a = src[f][i]
            val c = fixed[f][i]
            for (sh in intArrayOf(16, 8, 0)) worst = maxOf(worst, abs(((a shr sh) and 255) - ((c shr sh) and 255)))
        }
        assertTrue("worst change $worst", worst <= 6)
    }

    @Test
    fun theHoleUnderTheCarFadesToTheSurroundingColor() {
        val down = IntArray(s * s)
        val cx = s / 2
        for (y in 0 until s) for (x in 0 until s) {
            val d = sqrt(((x - cx) * (x - cx) + (y - cx) * (y - cx)).toDouble())
            down[y * s + x] = if (d < 22) 0xFF000000.toInt() else 0xFF787878.toInt()
        }
        BingCubeBlend.fadeHole(down, s)
        for (sh in intArrayOf(16, 8, 0)) {
            val center = (down[cx * s + cx] shr sh) and 255
            assertTrue("hole center channel $center", abs(center - 0x78) <= 4)
            val far = (down[5 * s + 5] shr sh) and 255
            assertEquals("a pixel far from the hole is untouched", 0x78, far)
        }
        // No hard black edge is left: every pixel is at least a mid gray.
        assertTrue(down.all { ((it shr 8) and 255) > 0x60 })
    }
}
