package app.vela.ui.place

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The original text is always hidden: per-line fill and ink from pixels, and collision-free layout. */
class PhotoTranslateHideTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun u(c: Int) = c.toLong() and 0xFFFFFFFFL
    private val W = 60; private val H = 24
    // Text box inside a 60x24 image: x 10..49, y 8..15; stripes of ink every third column stand in for glyphs.
    private fun image(bg: (Int, Int) -> Int, ink: Int): IntArray {
        val p = IntArray(W * H) { bg(it % W, it / W) }
        for (y in 9..14) for (x in 12..47) if (x % 3 != 0) p[y * W + x] = ink
        return p
    }
    private fun look(p: IntArray, ink: Long = 0xFF808080L) = decideLineLook(p, W, H, 10, 8, 49, 15, 3, ink)

    @Test fun whiteTextOnRedStaysWhiteOnRed() {
        val red = rgb(200, 16, 16)
        val l = look(image({ _, _ -> red }, rgb(255, 255, 255)), 0xFFFFFFFFL)
        assertEquals(u(red), l.fillArgb); assertNull(l.fillEndArgb)
        assertEquals(0xFFFFFFFFL, l.inkArgb)
    }

    @Test fun blackTextOnYellowStaysBlack() {
        val yellow = rgb(250, 220, 20)
        val l = look(image({ _, _ -> yellow }, rgb(10, 10, 10)))
        assertEquals(u(yellow), l.fillArgb)
        assertEquals(u(rgb(10, 10, 10)), l.inkArgb)
    }

    @Test fun lightTextOnNoisyDarkPhotoFillsWithTheDarkBackground() {
        val rnd = Random(7)
        val noisy = IntArray(W * H) { rgb(rnd.nextInt(90), rnd.nextInt(90), rnd.nextInt(90)) }
        for (y in 9..14) for (x in 12..47) if (x % 3 != 0) noisy[y * W + x] = rgb(232, 236, 226)
        // The ring is busy, so no ring fill: the fill comes from the background cluster inside the box.
        assertTrue(chooseBackdrop(ringColors(noisy, W, H, 10, 8, 49, 15, 3, null)) is Backdrop.Outline)
        val l = look(noisy)
        assertNotNull(l.fillArgb)
        assertTrue(argbLuminance(l.fillArgb!!) < 0.3f)
        assertTrue(argbLuminance(l.inkArgb) > 0.7f)
    }

    @Test fun twoToneSignGetsAGradientBetweenItsTwoColors() {
        val red = rgb(200, 16, 16); val blue = rgb(16, 16, 200)
        val l = look(image({ x, _ -> if (x < 30) red else blue }, rgb(255, 255, 255)))
        assertEquals(u(red), l.fillArgb)
        assertEquals(u(blue), l.fillEndArgb)
        assertEquals(0xFFFFFFFFL, l.inkArgb)
    }

    @Test fun noTwoTonesMeansNoFill() {
        val flat = IntArray(W * H) { rgb(90, 90, 90) }
        // Ring is uniform here, so a fill exists; a gradient-free noise box with a busy ring and no contrast does not.
        val rnd = Random(3)
        val mush = IntArray(W * H) { val v = 100 + rnd.nextInt(14); rgb(v, v, v) }
        assertNull(splitBoxClusters(mush, W, H, 10, 8, 49, 15))
        assertNotNull(look(flat).fillArgb)
    }

    // --- layout ---
    private val measure = { s: String, px: Float -> s.length * px * 0.5f }
    private val lineH = { px: Float -> px * 1.2f }
    private fun item(i: Int, cx: Float, cy: Float, w: Float, h: Float, size: Float, text: String = "Taishoken", priority: Float = w * h) =
        PlaceItem(i, LineFit(listOf(text), size), cx, cy, w, h, 0f, 0, false, priority)

    @Test fun separateBoxesAreUntouched() {
        val out = resolveCollisions(listOf(item(0, 50f, 20f, 100f, 20f, 18f), item(1, 50f, 80f, 100f, 20f, 18f)), measure, lineH)
        assertEquals(18f, out.getValue(0)!!.sizePx, 0.001f)
        assertEquals(18f, out.getValue(1)!!.sizePx, 0.001f)
    }

    @Test fun overlappingBoxesShrinkThenTheSmallerOneIsDropped() {
        val big = item(0, 50f, 20f, 100f, 20f, 18f)
        val small = item(1, 50f, 22f, 60f, 12f, 12f)
        val out = resolveCollisions(listOf(big, small), measure, lineH)
        assertNull(out.getValue(1))
        val kept = out.getValue(0)!!
        assertTrue(kept.sizePx <= 18f)
        assertTrue(kept.sizePx >= 18f * COLLISION_FLOOR_FRACTION - 0.01f)
    }

    @Test fun aShrinkAloneCanResolveANearMiss() {
        // Two stacked lines overlap by 4 px at 20 px; at 17 px each they clear, so both survive, smaller.
        val a = item(0, 50f, 20f, 100f, 20f, 20f)
        val b = item(1, 50f, 40f, 100f, 20f, 20f)
        val out = resolveCollisions(listOf(a, b), measure, lineH)
        assertNotNull(out.getValue(0)); assertNotNull(out.getValue(1))
        assertTrue(out.getValue(0)!!.sizePx < 20f && out.getValue(1)!!.sizePx < 20f)
    }

    @Test fun longTextInANarrowTallBlockWrapsInsideTheBlockHeight() {
        val fit = fitVerticalBlockText("Miso ramen shop open late", 24f, 70f, measure, 200f, lineH)!!
        assertTrue(fit.parts.size >= 2)
        assertTrue(fit.parts.all { measure(it, fit.sizePx) <= 70f + 0.01f })
        assertTrue(fit.parts.size * lineH(fit.sizePx) <= 200f)
        assertTrue(fit.parts.none { it.endsWith("…") })
    }

    @Test fun tinyBoxIsSkippedInsteadOfEllipsizedToAStub() {
        // At the 9 px floor a char is 4.5 px: 30 px holds 6 chars with the ellipsis, only 5 visible.
        assertNull(fitVerticalBlockText("Hello world again", 3f, 30f, measure, 10f, lineH))
        assertNull(fitVerticalBlockText("Hello world again", 3f, 8f, measure, 10f, lineH))
    }

    @Test fun ellipsisKeepsAtLeastSixLetters() {
        val fit = fitVerticalBlockText("Abcdefghijklmnop", 3f, 45f, measure, 0f, lineH)!!
        assertTrue(fit.parts[0].count { it != '…' } >= MIN_VISIBLE_CHARS)
    }

    // --- background choice, fill region, fit inside the block ---
    /** Big glyphs fill the box edge to edge (ink is the larger cluster) with the sign's ring outside. */
    private fun bigGlyphs(board: Int, ink: Int, frameLeft: Int? = null): IntArray {
        val p = IntArray(W * H) { board }
        for (y in 8..15) for (x in 10..49) if (x % 3 != 0) p[y * W + x] = ink
        if (frameLeft != null) for (y in 0 until H) for (x in 0..frameLeft) p[y * W + x] = rgb(25, 25, 25)
        return p
    }

    @Test fun darkTextOnAWhiteBoardWithADarkFrameNearbyFillsWhite() {
        val white = rgb(245, 245, 245); val dark = rgb(20, 20, 20)
        val l = look(bigGlyphs(white, dark, frameLeft = 9))
        assertEquals(u(white), l.fillArgb)
        assertEquals(u(dark), l.inkArgb)
    }

    @Test fun whiteTextFillingTheBoxOnRedFillsRed() {
        val red = rgb(200, 16, 16)
        val l = look(bigGlyphs(red, rgb(255, 255, 255)), 0xFFFFFFFFL)
        assertEquals(u(red), l.fillArgb)
        assertEquals(0xFFFFFFFFL, l.inkArgb)
    }

    @Test fun splitWithRingNamesTheRingClusterAsBackgroundWhateverTheArea() {
        val white = rgb(245, 245, 245); val dark = rgb(20, 20, 20)
        val p = bigGlyphs(white, dark)
        val ring = ringColors(p, W, H, 10, 8, 49, 15, 3, null)
        assertEquals(u(white), splitBoxClusters(p, W, H, 10, 8, 49, 15, ring)!!.background)
        assertEquals(u(dark), splitBoxClusters(p, W, H, 10, 8, 49, 15, ring)!!.ink)
    }

    @Test fun aBlendOfTwoColorsIsReplacedByTheNearestRealColor() {
        val real = u(rgb(200, 16, 16))
        val close = u(rgb(205, 20, 10))
        assertEquals(close, nearestRealColor(close, listOf(real)))
        val mixed = u(rgb(150, 200, 40))
        assertEquals(real, nearestRealColor(mixed, listOf(real)))
    }

    private fun fl(i: Int, cx: Float, cy: Float, w: Float, h: Float, fill: Long? = u(rgb(240, 240, 240)), vertical: Boolean = false, angle: Float = 0f) =
        FillLine(i, cx, cy, w, h, angle, fill, vertical)

    @Test fun fillGrowsSixPercentOfTheThickness() {
        assertEquals(1.2f, fillGrowPx(100f, 20f), 0.001f)
        assertEquals(0.6f, fillGrowPx(10f, 80f), 0.001f)
    }

    @Test fun stackedLinesOfOneColorBridgeTheirGap() {
        val b = fillBridges(listOf(fl(0, 50f, 10f, 80f, 10f), fl(1, 50f, 26f, 80f, 10f)))
        assertEquals(3f, b.getValue(0)[1], 0.001f); assertEquals(0f, b.getValue(0)[0], 0.001f)
        assertEquals(3f, b.getValue(1)[0], 0.001f); assertEquals(0f, b.getValue(1)[1], 0.001f)
    }

    @Test fun differentColorsOrFarLinesAreNotBridged() {
        val diff = fillBridges(listOf(fl(0, 50f, 10f, 80f, 10f), fl(1, 50f, 26f, 80f, 10f, fill = u(rgb(200, 16, 16)))))
        assertTrue(diff.getValue(0).all { it == 0f } && diff.getValue(1).all { it == 0f })
        val far = fillBridges(listOf(fl(0, 50f, 10f, 80f, 10f), fl(1, 50f, 60f, 80f, 10f)))
        assertTrue(far.getValue(0).all { it == 0f })
        val apart = fillBridges(listOf(fl(0, 20f, 10f, 30f, 10f), fl(1, 90f, 26f, 30f, 10f)))
        assertTrue(apart.getValue(0).all { it == 0f })
    }

    @Test fun sideBySideColumnsOfAVerticalSignBridgeSideways() {
        val b = fillBridges(listOf(fl(0, 10f, 50f, 10f, 80f, vertical = true), fl(1, 26f, 50f, 10f, 80f, vertical = true)))
        assertEquals(3f, b.getValue(0)[3], 0.001f); assertEquals(3f, b.getValue(1)[2], 0.001f)
    }

    @Test fun verticalBlockTextStaysInsideTheBlockWidthOrIsSkipped() {
        val fit = fitVerticalBlockText("Miso ramen shop", 40f, 40f, measure, 200f, lineH)
        assertTrue(fit == null || fit.parts.all { measure(it, fit.sizePx) <= 40f + 0.01f })
        assertNull(fitVerticalBlockText("Taishoken", 24f, 24f, measure, 200f, lineH))
    }
}
