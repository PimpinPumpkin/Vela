package app.vela.parking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.tan

/** Pure-JVM pins for SignPreprocess (no Android types, runs in unit tests). */
class SignPreprocessTest {
    private fun gray(w: Int, h: Int, v: Int) = SignPreprocess.Gray(w, h, IntArray(w * h) { v })

    @Test fun `gray keeps the usual luma weights`() {
        val white = SignPreprocess.fromArgb(intArrayOf(-1), 1, 1)
        assertEquals(255, white.px[0])
        val black = SignPreprocess.fromArgb(intArrayOf(-0x1000000), 1, 1)
        assertEquals(0, black.px[0])
        val red = SignPreprocess.fromArgb(intArrayOf(-0x10000), 1, 1)
        assertEquals(54, red.px[0])
    }

    @Test fun `stretch pivots around mid gray`() {
        val g = SignPreprocess.Gray(3, 1, intArrayOf(0, 128, 255))
        val s = SignPreprocess.stretch(g).px
        assertEquals(0, s[0])
        assertEquals(128, s[1])
        assertEquals(255, s[2])
    }

    @Test fun `otsu splits a bimodal image`() {
        val px = IntArray(200) { if (it < 100) 20 else 230 }
        val g = SignPreprocess.Gray(20, 10, px)
        val b = SignPreprocess.binarize(g, SignPreprocess.otsuLevel(g)).px
        assertEquals(100, b.count { it == 0 })
        assertEquals(100, b.count { it == 255 })
    }

    @Test fun `invert twice is identity`() {
        val g = SignPreprocess.Gray(4, 4, IntArray(16) { it * 17 % 256 })
        val twice = SignPreprocess.invert(SignPreprocess.invert(g)).px
        assertTrue(twice.contentEquals(g.px))
    }

    @Test fun `scale and crop keep geometry`() {
        val g = gray(120, 160, 200)
        val s = SignPreprocess.scaleToHeight(g, 80)
        assertEquals(80, s.h)
        assertEquals(60, s.w)
        val same = SignPreprocess.downsampleMax(gray(100, 80, 7), 1600)
        assertEquals(100, same.w)
        val c = SignPreprocess.crop(g, -5, -5, 1000, 1000)
        assertEquals(120, c.w)
        assertEquals(160, c.h)
    }

    @Test fun `zoom box finds dark text and skips blank`() {
        val px = IntArray(100 * 60) { 255 }
        for (y in 20..39) for (x in 30..69) px[y * 100 + x] = 0
        val zb = SignPreprocess.zoomBox(SignPreprocess.Gray(100, 60, px))
        assertTrue(zb[0] <= 30 && zb[1] <= 20 && zb[2] >= 70 && zb[3] >= 40)
        assertTrue((zb[2] - zb[0]) * (zb[3] - zb[1]) < 100 * 60)
        val blank = SignPreprocess.zoomBox(gray(100, 60, 200))
        assertTrue(blank.contentEquals(intArrayOf(0, 0, 100, 60)))
    }

    @Test fun `flat image has no skew`() {
        assertEquals(0f, SignPreprocess.skewDegrees(gray(200, 100, 200)))
    }

    @Test fun `tilted line deskews through the roundtrip`() {
        for (tilt in floatArrayOf(7f, -6f)) {
            val px = IntArray(100 * 100) { 255 }
            val slope = tan(Math.toRadians(tilt.toDouble()))
            for (x in 10..89) {
                val y = (50 + slope * (x - 50)).toInt()
                for (dy in -2..2) {
                    val yy = (y + dy).coerceIn(0, 99)
                    px[yy * 100 + x] = 0
                }
            }
            val g = SignPreprocess.Gray(100, 100, px)
            val skew = SignPreprocess.skewDegrees(g)
            assertTrue("tilt $tilt read as $skew", abs(abs(skew) - abs(tilt)) < 2.5f)
            val flat = SignPreprocess.rotate(g, skew)
            assertTrue("residual ${SignPreprocess.skewDegrees(flat)}", abs(SignPreprocess.skewDegrees(flat)) < 1.5f)
        }
    }
}
