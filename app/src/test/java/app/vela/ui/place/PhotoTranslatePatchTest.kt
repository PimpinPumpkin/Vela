package app.vela.ui.place

import app.vela.core.phototext.PhotoQuad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoTranslatePatchTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun uniformRingFillsWithItsMedianColor() {
        val ring = List(200) { rgb(120 + it % 5, 80, 60) }
        val choice = chooseBackdrop(ring)
        assertTrue(choice is Backdrop.Fill)
        assertEquals(0xFF7A503CL, (choice as Backdrop.Fill).argb)
    }

    @Test fun uniformRingWithAFewOutliersStillFills() {
        val ring = List(180) { rgb(200, 30, 30) } + List(20) { rgb(10, 10, 10) }
        assertTrue(chooseBackdrop(ring) is Backdrop.Fill)
    }

    @Test fun mixedRingChoosesOutline() {
        val ring = List(100) { rgb(220, 30, 30) } + List(100) { rgb(30, 30, 220) }
        assertEquals(Backdrop.Outline, chooseBackdrop(ring))
    }

    @Test fun emptyRingChoosesOutline() {
        assertEquals(Backdrop.Outline, chooseBackdrop(emptyList()))
    }

    @Test fun sampledBackdropReadsTheRingOutsideTheBox() {
        val w = 20; val h = 10
        val pixels = IntArray(w * h) { rgb(240, 240, 240) }
        for (y in 3..6) for (x in 5..14) pixels[y * w + x] = rgb(0, 0, 0) // glyph box
        val choice = sampledBackdrop(pixels, w, h, 5, 3, 14, 6, 2)
        assertEquals(Backdrop.Fill(0xFFF0F0F0L), choice)
    }

    @Test fun outlineIsOppositeOfInk() {
        assertEquals(0xFF000000L, outlineColorFor(0xFFFFFFFFL))
        assertEquals(0xFFFFFFFFL, outlineColorFor(0xFF101010L))
    }

    @Test fun softEdgeIsOneToTwoPixels() {
        assertEquals(1f, softEdgePx(4f), 0.001f)
        assertEquals(2f, softEdgePx(400f), 0.001f)
    }

    @Test fun quadInsideThePhotoIsUnchanged() {
        val q = PhotoQuad(0.5f, 0.5f, 0.2f, 0.1f, 0f)
        val c = clampQuadToPhoto(q)!!
        assertEquals(q.centerX, c.centerX, 1e-5f); assertEquals(q.width, c.width, 1e-5f); assertEquals(q.height, c.height, 1e-5f)
    }

    @Test fun quadPastTheLeftEdgeIsCutToThePhoto() {
        val c = clampQuadToPhoto(PhotoQuad(0.05f, 0.5f, 0.3f, 0.1f, 0f))!!
        assertEquals(0f, c.left, 1e-5f)
        assertEquals(0.2f, c.right, 1e-5f)
        assertEquals(0.2f, c.width, 1e-5f)
        assertEquals(0.1f, c.height, 1e-5f)
    }

    @Test fun rotatedQuadStaysInsideTheBounds() {
        val c = clampQuadToPhoto(PhotoQuad(0.1f, 0.1f, 0.5f, 0.1f, -10f))!!
        val rad = Math.toRadians(c.angleDegrees.toDouble())
        val ex = (c.width * Math.abs(Math.cos(rad)) + c.height * Math.abs(Math.sin(rad))) / 2
        assertTrue(c.centerX - ex >= -1e-4)
        assertTrue(c.width < 0.5f)
    }

    @Test fun quadEntirelyOffThePhotoIsDropped() {
        assertNull(clampQuadToPhoto(PhotoQuad(-0.5f, 0.5f, 0.2f, 0.1f, 0f)))
    }

    @Test fun rotatedBoundsStayInTheImage() {
        val b = rotatedBoundsPx(PhotoQuad(0.02f, 0.5f, 0.3f, 0.1f, 0f), 100, 100)
        assertEquals(0, b[0]); assertTrue(b[2] in b[0]..99)
    }

    @Test fun strayBracketsAndBarsAreStripped() {
        assertEquals("General", cleanTranslatedLine("General]"))
        assertEquals("Crow", cleanTranslatedLine("| Crow"))
        assertEquals("Ramen", cleanTranslatedLine("「Ramen"))
        assertEquals("Ramen", cleanTranslatedLine("[Ramen]"))
        assertEquals("Whiskey (S)", cleanTranslatedLine("Whiskey (S)"))
        assertEquals("Annex", cleanTranslatedLine("[Annex"))
    }

    @Test fun punctuationOnlyFragmentsBecomeEmpty() {
        for (s in listOf("]", "|", "「", "[ ]", "...", "  ")) assertEquals("for '$s'", "", cleanTranslatedLine(s))
    }

    @Test fun verticalBlockNeedsATallNarrowBox() {
        assertTrue(isVerticalBlock(40f, 200f, 0f))
        assertTrue(!isVerticalBlock(200f, 40f, 0f))
        assertTrue(!isVerticalBlock(100f, 120f, 0f))
        assertTrue(!isVerticalBlock(40f, 200f, 90f))
    }

    @Test fun verticalBlockTextIsHorizontalAndSizedToTheColumnWidth() {
        val measure = { s: String, px: Float -> s.length * px * 0.5f }
        val fit = fitVerticalBlockText("Miso ramen", 50f, 400f, measure)!!
        assertEquals(listOf("Miso ramen"), fit.parts)
        assertEquals(40f, fit.sizePx, 0.001f)
    }

    @Test fun verticalBlockTextShrinksThenEllipsizes() {
        val measure = { s: String, px: Float -> s.length * px * 0.5f }
        val shrunk = fitVerticalBlockText("Miso ramen shop", 50f, 150f, measure)!!
        assertNotNull(shrunk)
        assertTrue(shrunk.sizePx < 40f)
        val ell = fitVerticalBlockText("A very long vertical sign translation", 20f, 60f, measure)!!
        assertTrue(ell.parts[0].endsWith("…"))
        assertTrue(measure(ell.parts[0], ell.sizePx) <= 60f)
        assertNull(fitVerticalBlockText("", 20f, 60f, measure))
    }
}
