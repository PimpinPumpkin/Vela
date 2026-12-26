package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A fill covers its own line and never a neighbor that stays as photographed (synthetic boxes). */
class PhotoTranslatePatchFitTest {
    // Own line 100 x 10 centered on the origin; its grown fill is 16 px taller on each side.
    private val own = floatArrayOf(-50f, -5f, 50f, 5f)
    private val grown = floatArrayOf(-58f, -17f, 58f, 17f)

    @Test
    fun aLineAboveIsNotCovered() {
        val above = floatArrayOf(-50f, -16f, 80f, -6f) // the printed English line right over the own box
        val t = trimFillRect(grown, own, listOf(above))
        assertEquals(0f, rectOverlap(t, above), 0.001f)
        assertEquals(-6f, t[1], 0.001f) // top moved down to the neighbor's bottom
        assertTrue(t[1] <= own[1]) // never into the own glyphs
        assertTrue(t[3] >= own[3])
    }

    @Test
    fun aLineBesideIsNotCoveredAndOwnBoxIsKept() {
        val right = floatArrayOf(52f, -5f, 120f, 5f)
        val t = trimFillRect(grown, own, listOf(right))
        assertEquals(0f, rectOverlap(t, right), 0.001f)
        assertTrue(t[2] >= own[2] && t[0] <= own[0])
    }

    @Test
    fun aNeighborTouchingTheOwnBoxIsTrimmedAsFarAsTheOwnBoxAllows() {
        val touching = floatArrayOf(-50f, -12f, 50f, -4f) // overlaps the own top by 1 px: cannot be fully excluded
        val t = trimFillRect(grown, own, listOf(touching))
        assertEquals(own[1], t[1], 0.001f)
    }

    @Test
    fun theSameTextAsTheOwnBoxIsIgnoredAndFarBoxesChangeNothing() {
        val dup = floatArrayOf(-49f, -4f, 49f, 4f)
        val far = floatArrayOf(-50f, 40f, 50f, 50f)
        assertTrue(trimFillRect(grown, own, listOf(dup, far)).contentEquals(grown))
    }

    @Test
    fun aNeighborAboveAndBelowAreBothAvoided() {
        val a = floatArrayOf(-50f, -16f, 50f, -6f); val b = floatArrayOf(-50f, 6f, 50f, 16f)
        val t = trimFillRect(grown, own, listOf(a, b))
        assertEquals(0f, rectOverlap(t, a), 0.001f); assertEquals(0f, rectOverlap(t, b), 0.001f)
    }

    private fun line(i: Int, para: Int, cx: Float, w: Float, text: String) = BlockLine(i, para, cx, 100f, w, 20f, -1, "原文", text, 0f)
    private val measure: StyledMeasure = { s, px, _, _ -> s.length * px * 0.5f }

    @Test
    fun aTextThatDoesNotFitShrinksToTheFloorThenEllipsizes() {
        val l = listOf(line(0, 0, 200f, 100f, "A very long translated dish name that cannot fit"))
        assertTrue(layoutBlocks(l, measure, 0f, 0f).isEmpty()) // default contract: the line stays as photographed
        val e = layoutBlocks(l, measure, 0f, 0f, ellipsize = true).getValue(0)
        assertTrue(e.text.endsWith("…"))
        assertTrue(measure(e.text, e.sizePx, false, 0f) <= 100.5f)
    }
}
