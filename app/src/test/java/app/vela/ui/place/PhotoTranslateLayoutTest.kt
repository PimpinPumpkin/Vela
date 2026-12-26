package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoTranslateLayoutTest {
    // Half an em per character, a little more in bold, plus spacing after every character.
    private val measure: StyledMeasure = { t, px, bold, track -> t.length * px * ((if (bold) 0.55f else 0.5f) + track) }

    private fun line(i: Int, para: Int, y: Float, w: Float, h: Float, orig: String, tr: String, run: Float = 5f, x: Float = 500f, gap: Float = 0.06f) =
        BlockLine(i, para, x, y, w, h, -1, orig, tr, run, gap)

    @Test
    fun wrappedSentenceOnFirstLineIsFlowedOverBothLines() {
        // The translator put the whole translation on line 1 and left line 2 blank (range 0,0).
        val text = "Black Brioche Bun, Sesame Salmon Fillet, Avocado, Egg, Potato Pancake, Pickled Onions, Arugula & Lemon Chive Fraiche Sauce"
        val laid = layoutBlocks(
            listOf(
                line(0, 7, 100f, 700f, 26f, "Black Bun Brioche, Filet de Saumon au Sesame, Avocat, Oeuf, Galette de Pomme de terre, Pickles", text),
                line(1, 7, 136f, 500f, 26f, "d'Oignons, Roquette & Sauce Creme fraiche Ciboulette Citronnee", ""),
            ),
            measure,
        )
        assertEquals(2, laid.size)
        assertEquals(laid.getValue(0).sizePx, laid.getValue(1).sizePx, 0f)
        assertEquals(text, (laid.getValue(0).text + " " + laid.getValue(1).text).trim())
        assertTrue(laid.getValue(1).text.isNotEmpty())
    }

    @Test
    fun oneSizePerBlockAndSiblingBlocksOfOneHeightMatch() {
        val lines = listOf(
            line(0, 1, 100f, 600f, 24f, "Le Smash & Frites du Nord - 19", "The Smash & Northern Fries - 19"),
            line(1, 2, 130f, 700f, 27f, "Bun Brioche aux grains, Steak de Boeuf Angus", "Brioche bun with grains, Angus beef steak"),
            line(2, 2, 160f, 400f, 25f, "de Pomme de terre, Oignons confits", "potato pancake, candied onions"),
            line(3, 3, 200f, 650f, 22f, "Le Canard & Frites du Nord - 21", "The Duck & Northern Fries - 21"),
        )
        val laid = layoutBlocks(lines, measure)
        val sizes = laid.values.map { it.sizePx }.toSet()
        assertEquals("all four blocks share one size class", 1, sizes.size)
        assertEquals(laid.getValue(1).sizePx, laid.getValue(2).sizePx, 0f)
    }

    @Test
    fun overflowingBlockShrinksTogetherNeverBelowSeventyPercent() {
        val long = "word ".repeat(26).trim()
        val lines = listOf(
            line(0, 1, 100f, 600f, 26f, "x".repeat(60), long),
            line(1, 1, 136f, 600f, 26f, "x".repeat(60), ""),
        )
        val nominal = 26f * NOMINAL_FRACTION
        val laid = layoutBlocks(lines, measure)
        val a = laid.getValue(0); val b = laid.getValue(1)
        assertEquals(a.sizePx, b.sizePx, 0f)
        assertTrue(a.sizePx < nominal)
        assertTrue(a.sizePx >= nominal * BLOCK_MIN_FRACTION - 0.01f)
    }

    @Test
    fun blockThatCannotFitIsLeftWhollyUntouched() {
        val lines = listOf(
            line(0, 1, 100f, 100f, 26f, "abcd efgh", "an extremely long translated sentence that cannot fit"),
            line(1, 1, 136f, 100f, 26f, "abcd efgh", ""),
            line(2, 2, 200f, 400f, 26f, "abcd efgh", "short"),
        )
        val laid = layoutBlocks(lines, measure)
        assertNull(laid[0]); assertNull(laid[1])
        assertEquals("short", laid.getValue(2).text)
    }

    @Test
    fun boldFollowsTheStrokeAndSpacingFollowsTheWidth() {
        val lines = listOf(
            line(0, 1, 100f, 500f, 26f, "Item name one", "Item name one", run = 6.5f),
            line(1, 2, 140f, 500f, 26f, "regular text here", "regular text here", run = 5f),
            line(2, 3, 180f, 500f, 26f, "another regular line", "another regular line", run = 5f),
            line(3, 4, 220f, 500f, 26f, "third regular line", "third regular line", run = 5f),
            // Wide gaps between the letters of the photo's own type: spaced capitals.
            line(4, 5, 260f, 900f, 26f, "NOS SAUCES MAISON", "OUR HOUSE SAUCES", run = 5f, gap = 0.12f),
        )
        val laid = layoutBlocks(lines, measure)
        assertTrue(laid.getValue(0).bold)
        assertFalse(laid.getValue(1).bold)
        assertEquals(0f, laid.getValue(1).trackingEm, 0f)
        assertTrue(laid.getValue(4).trackingEm > 0f)
        assertEquals(0f, laid.getValue(2).trackingEm, 0f)
    }

    @Test
    fun leadingStarIsNotTranslatedIntoAnAsterisk() {
        assertEquals("The Veggie", stripLeadingDecoration("*The Veggie"))
        assertEquals("The Veggie", stripLeadingDecoration("★ The Veggie"))
        assertTrue(startsWithDecoration("*Le Vege"))
        assertFalse(startsWithDecoration("Le Vege"))
        val laid = layoutBlocks(listOf(line(0, 1, 100f, 600f, 26f, "*Le Vege & Frites", "*The Veggie & Fries")), measure)
        assertEquals("The Veggie & Fries", laid.getValue(0).text)
        assertTrue("the fill starts after the icon", laid.getValue(0).w < 600f)
    }

    @Test
    fun textKeepsTheOriginalLinePitch() {
        val lines = listOf(
            line(0, 1, 100f, 600f, 24f, "aaaa bbbb cccc", "aaaa bbbb cccc dddd eeee"),
            line(1, 1, 136.8f, 600f, 27f, "aaaa bbbb cccc", ""),
            line(2, 1, 172f, 600f, 24f, "aaaa bbbb cccc", ""),
        )
        val laid = layoutBlocks(lines, measure)
        val pitch1 = laid.getValue(1).textCy - laid.getValue(0).textCy
        val pitch2 = laid.getValue(2).textCy - laid.getValue(1).textCy
        assertEquals(pitch1, pitch2, 0.01f)
        assertEquals(36f, pitch1, 1f)
    }

    @Test
    fun sizeClassesSplitOnLargeGapsOnly() {
        val classes = sizeClassHeights(listOf(20f, 22f, 24f, 26f, 28f, 60f))
        assertEquals(classes[0], classes[4], 0f)
        assertTrue(classes[5] > classes[0] * 2f)
    }

    @Test
    fun flowBreaksNearTheOriginalCharacterShares() {
        val r = flowText("aa bb cc dd ee ff gg hh", listOf(100f, 100f), listOf(10, 10), false) { s, _ -> s.length <= 20 }!!
        assertEquals(2, r.size)
        assertEquals(r[0].length.toFloat(), r[1].length.toFloat(), 3f)
    }

    @Test
    fun englishLongerThanTheOriginalContinuesIntoFreePaperNeverIntoANeighbor() {
        val free = layoutBlocks(
            listOf(
                BlockLine(0, 1, 100f, 100f, 40f, 26f, -1, "緑茶", "Green tea soda water", 5f),
                BlockLine(1, 2, 330f, 100f, 60f, 26f, -1, "400", "400 yen", 5f),
            ),
            measure, 0f, 600f,
        )
        val a = free.getValue(0)
        assertEquals("Green tea soda water", a.text)
        assertTrue("left edge stays on the original", measure(a.text, a.sizePx, a.bold, 0f) <= 40f + (300f - 13f - 120f) + 0.5f)
        // The same line with a neighbor 6 px away has no room to grow: the block stays untouched.
        val blocked = layoutBlocks(
            listOf(
                BlockLine(0, 1, 100f, 100f, 40f, 26f, -1, "緑茶", "Green tea soda water", 5f),
                BlockLine(1, 2, 146f, 100f, 40f, 26f, -1, "400", "400 yen", 5f),
            ),
            measure, 0f, 600f,
        )
        assertNull(blocked[0])
    }

    @Test
    fun standalonePriceDropsApproxAndNeverEllipsizesInTightColumn() {
        val lines = listOf(
            BlockLine(0, 1, 100f, 100f, 36f, 18f, -1, "47元", "≈ $5.82", 3f),
            BlockLine(1, 2, 145f, 100f, 40f, 18f, -1, "next", "next", 3f),
        )
        val laid = layoutBlocks(lines, measure, 0f, 400f, ellipsize = true, minTextPx = 21f)
        val p = laid.getValue(0)
        assertEquals("$5.82", p.text)
        assertFalse(p.text.contains("…"))
    }

    @Test
    fun tightMultiLineBlockCapsFontSizeToVerticalPitch() {
        val lines = listOf(
            BlockLine(0, 1, 100f, 100f, 200f, 16f, -1, "チャーシュー", "Chashu", 3f),
            BlockLine(1, 1, 100f, 112f, 200f, 16f, -1, "Sliced Pork", "Sliced Pork", 3f),
        )
        val laid = layoutBlocks(lines, measure, 0f, 400f, ellipsize = true, minTextPx = 21f)
        assertTrue(laid.getValue(0).sizePx <= 12f * 0.85f)
    }
}
