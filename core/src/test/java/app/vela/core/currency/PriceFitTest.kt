package app.vela.core.currency

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PriceFitTest {
    /** Every glyph is 0.5 of the size wide, so widths are easy to reason about. */
    private val measure = PriceTextMeasure { s, px -> s.length * 0.5f * px }

    private fun slot(cx: Float, w: Float, h: Float = 20f, cy: Float = 100f) = PriceSlot(cx, cy, w, h)

    @Test fun fullTextWhenItFits() {
        val f = PriceFitter.fitOne(slot(100f, 120f), "≈ $12.95", measure, 0f, 400f, null)
        assertEquals("≈ $12.95", f.text)
        assertEquals(17f, f.sizePx, 0.01f)
    }

    @Test fun dropsTheApproxSignBeforeShrinking() {
        // "≈ $12.95" is 8 chars: 8 * 8.5 = 68 + 6 pad > 66; "$12.95" is 6 chars: 51 + 6 = 57 fits at the start size.
        val f = PriceFitter.fitOne(slot(100f, 64f), "≈ $12.95", measure, 0f, 400f, null)
        assertEquals("$12.95", f.text)
        assertEquals(17f, f.sizePx, 0.01f)
    }

    @Test fun shrinksDownToTheFloorBeforeGrowing() {
        // 6 chars at 14 px (the floor) = 42 + 6 pad = 48 <= 50: shrunk, box stays the original width.
        val f = PriceFitter.fitOne(slot(100f, 50f), "≈ $12.95", measure, 0f, 400f, null)
        assertEquals("$12.95", f.text)
        assertTrue(f.sizePx >= 14f - 0.01f && f.sizePx < 17f)
        assertEquals(50f, f.right - f.left, 0.01f)
    }

    @Test fun growsSidewaysSymmetricallyOnlyBelowTheFloor() {
        val f = PriceFitter.fitOne(slot(100f, 30f), "≈ $12.95", measure, 0f, 400f, null)
        assertEquals(14f, f.sizePx, 0.01f)
        assertEquals(42f + 6f, f.right - f.left, 0.01f)
        assertEquals(100f, (f.left + f.right) / 2f, 0.01f)
    }

    @Test fun neighborsClampTheGrowthAndTheTextShrinksFurther() {
        // Room: 20 px each side of the center (a 40 px box); the text needs 48 at the floor, so it goes below the floor.
        val f = PriceFitter.fitOne(slot(100f, 30f), "≈ $12.95", measure, 80f, 120f, null)
        assertTrue(f.sizePx < 14f)
        assertTrue(f.left >= 80f - 0.01f && f.right <= 120f + 0.01f)
        assertTrue(measure.width(f.text, f.sizePx) + 6f <= f.right - f.left + 0.01f)
    }

    @Test fun boxAlwaysCoversTheOriginalEvenWhenNeighborsAreClose() {
        val f = PriceFitter.fitOne(slot(100f, 60f), "≈ $12.95", measure, 90f, 110f, null)
        assertTrue(f.left <= 70f + 0.01f && f.right >= 130f - 0.01f)
    }

    @Test fun textIsAlwaysASingleLine() {
        for (w in listOf(10f, 30f, 50f, 120f)) {
            assertTrue(!PriceFitter.fitOne(slot(100f, w), "≈ $12.95", measure, 0f, 400f, null).text.contains('\n'))
        }
    }

    @Test fun aRowOfNarrowColumnsSharesOneSizeAndOneBaseline() {
        // Eight prices at 60 px pitch, the column boxes 44 px wide, the text line centers a pixel or two apart.
        val slots = (0 until 8).map { PriceSlot(50f + it * 60f, 200f + (it % 3), 44f, 20f) }
        val texts = List(8) { "≈ $12.95" }
        val fits = PriceFitter.fitAll(slots, texts, measure, 0f, 600f)
        assertEquals(1, fits.map { it.sizePx }.distinct().size)
        assertEquals(1, fits.map { it.cy }.distinct().size)
        for ((i, f) in fits.withIndex()) {
            assertTrue(!f.text.contains('\n'))
            assertTrue(f.left <= slots[i].cx - 22f + 0.01f && f.right >= slots[i].cx + 22f - 0.01f)
            if (i > 0) assertTrue(fits[i - 1].right <= f.left + 0.01f)
        }
    }

    @Test fun aWiderPriceDoesNotLetItsRowKeepALargerSize() {
        val slots = listOf(PriceSlot(50f, 100f, 40f, 20f), PriceSlot(200f, 100f, 120f, 20f))
        val fits = PriceFitter.fitAll(slots, listOf("≈ $1,234.50", "≈ $9"), measure, 0f, 400f)
        assertEquals(fits[0].sizePx, fits[1].sizePx, 0.01f)
    }

    @Test fun separateTextLinesKeepTheirOwnSize() {
        val slots = listOf(PriceSlot(50f, 40f, 40f, 20f), PriceSlot(50f, 160f, 120f, 20f))
        val fits = PriceFitter.fitAll(slots, listOf("≈ $12.95", "≈ $12.95"), measure, 0f, 400f)
        assertTrue(fits[0].sizePx != fits[1].sizePx)
        assertEquals(2, PriceFitter.rows(slots).size)
    }
}
