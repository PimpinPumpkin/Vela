package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoTranslateTierSamplingTest {
    private fun input(h: Float, nominal: Float, fitted: Float, block: Int = 0) =
        TierLineInput(h, nominal, fitted, block)

    @Test fun menuBodyLinesWithinTenPercentShareOneSize() {
        // Davis menu fixture shape: 23 body lines, heights 100..110 (10% spread), one column.
        val inputs = (0 until 23).map { i ->
            val h = 100f + i * (10f / 22f)
            input(h, h * 0.5f, h * 0.5f, block = 1)
        }
        val sizes = tierFontSizes(inputs)
        assertEquals(23, sizes.size)
        assertEquals(1, sizes.toSet().size)
        assertEquals(50f, sizes.first(), 0.001f) // smallest fitted size of the group
    }

    @Test fun titleOnePointSixTallerGetsSecondTier() {
        val inputs = listOf(input(160f, 80f, 80f)) + (0 until 5).map { input(100f, 50f, 50f) }
        val sizes = tierFontSizes(inputs)
        assertEquals(2, sizes.toSet().size)
        assertTrue(sizes[0] > sizes[1])
        assertEquals(80f, sizes[0], 0.001f)
        assertEquals(50f, sizes[1], 0.001f)
    }

    @Test fun overflowingLineShrinksWholeTier() {
        val inputs = listOf(input(100f, 50f, 50f), input(102f, 51f, 51f), input(101f, 50.5f, 40f))
        val sizes = tierFontSizes(inputs)
        assertEquals(listOf(40f, 40f, 40f), sizes)
    }

    @Test fun ellipsizeOnlyBelowSixtyPercentFloor() {
        // Nominal 50 -> floor 30. A line needing 10px stops at 30 and ellipsizes instead.
        val inputs = listOf(input(100f, 50f, 50f), input(100f, 50f, 10f))
        val sizes = tierFontSizes(inputs)
        assertEquals(30f, sizes[0], 0.001f)
        assertEquals(30f, sizes[1], 0.001f)
        assertTrue(needsEllipsizeAtTier(10f, sizes[1]))
        assertFalse(needsEllipsizeAtTier(50f, sizes[0]))
        assertEquals(30f, tierSizeForGroup(inputs), 0.001f)
    }

    @Test fun atMostFourTiersPerPhoto() {
        val heights = listOf(100f, 120f, 144f, 173f, 207f, 249f) // each >15% above the last
        val inputs = heights.map { input(it, it * 0.5f, it * 0.5f) }
        val sizes = tierFontSizes(inputs)
        assertTrue("tiers=${sizes.toSet()}", sizes.toSet().size <= 4)
    }

    @Test fun differentBlocksDoNotShareTier() {
        val inputs = listOf(input(100f, 50f, 35f, block = 1), input(100f, 50f, 45f, block = 2))
        val sizes = tierFontSizes(inputs)
        assertEquals(35f, sizes[0], 0.001f)
        assertEquals(45f, sizes[1], 0.001f)
    }

    @Test fun medianArgbTakesPerChannelMedian() {
        val colors = listOf(0xFF102030.toInt(), 0xFF204060.toInt(), 0xFF305090.toInt())
        assertEquals(0xFF204060.toInt(), medianArgb(colors))
        assertNull(medianArgb(emptyList()))
    }

    @Test fun sampledBackgroundUsesRingOutsideGlyphBox() {
        val w = 10; val h = 10
        val green = 0xFF00AA00.toInt(); val red = 0xFFFF0000.toInt()
        val pixels = IntArray(w * h) { green }
        for (y in 4..5) for (x in 3..6) pixels[y * w + x] = red // glyph box interior
        val bg = sampledBackgroundArgb(pixels, w, h, 3, 4, 6, 5, 2)
        assertEquals(0xFF00AA00L, bg)
    }

    @Test fun gradientEndsDetectGradientBackground() {
        val w = 20; val h = 10
        val white = 0xFFFFFFFF.toInt(); val black = 0xFF000000.toInt()
        val pixels = IntArray(w * h) { i -> if ((i % w) < 10) white else black }
        val ends = sampledGradientEndsArgb(pixels, w, h, 8, 4, 12, 5, 3)!!
        assertNotEquals(ends.first, ends.second)
        assertTrue(gradientDiffers(ends.first, ends.second))
        assertFalse(gradientDiffers(0xFF808080L, 0xFF858585L))
    }

    @Test fun featherAlphaFallsOffAcrossBand() {
        assertEquals(0.18f, featherAlpha(0f, 20f, 0.18f), 0.001f)
        assertEquals(0f, featherAlpha(20f, 20f, 0.18f), 0.001f)
        val mid = featherAlpha(10f, 20f, 0.18f)
        assertTrue(mid > 0f && mid < 0.18f)
    }

    @Test fun inkKeepsOriginalOrFallsBackForContrast() {
        // Dark ink on light sampled background stays.
        assertEquals(0xFF111111L, inkForBackground(0xFFF5F5F5L, 0xFF111111L))
        // White ink on white background falls back to black.
        assertEquals(0xFF000000L, inkForBackground(0xFFFFFFFFL, 0xFFFFFFFFL))
        // Black ink on black background falls back to white.
        assertEquals(0xFFFFFFFFL, inkForBackground(0xFF000000L, 0xFF000000L))
        assertTrue(contrastRatio(0xFF000000L, 0xFFFFFFFFL) > contrastRatio(0xFF777777L, 0xFF888888L))
    }
}
