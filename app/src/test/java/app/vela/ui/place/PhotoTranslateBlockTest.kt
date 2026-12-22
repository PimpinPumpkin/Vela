package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Round 2 layout rules (synthetic blocks): one weight per size class, and text stays inside its column. */
class PhotoTranslateBlockTest {
    private val measure: StyledMeasure = { s, px, _, _ -> s.length * px * 0.5f }
    private fun line(i: Int, cy: Float, w: Float, text: String, run: Float) =
        BlockLine(i, -1, 100f + w / 2f, cy, w, 20f, -1, "焼き鳥", text, run)

    @Test
    fun oneJitteryStrokeDoesNotMakeOneLineBold() {
        val lines = listOf(line(0, 100f, 100f, "Grilled skewers", 3f), line(1, 140f, 100f, "Chilled tomato", 3f), line(2, 180f, 100f, "Fried chicken", 3.5f), line(3, 220f, 100f, "Draft beer", 3f))
        assertTrue(layoutBlocks(lines, measure, 0f, 1000f).getValue(2).bold) // old rule: this one reads bold
        val blocks = layoutBlocks(lines, measure, 0f, 1000f, ellipsize = true)
        assertEquals(setOf(false), blocks.values.map { it.bold }.toSet())
    }

    @Test
    fun aMuchHeavierLineStaysBold() {
        val lines = listOf(line(0, 100f, 100f, "Dish name", 3f), line(1, 140f, 100f, "Dish name", 3f), line(2, 180f, 100f, "Dish name", 3f), line(3, 220f, 100f, "Heading", 5f))
        val out = layoutBlocks(lines, measure, 0f, 1000f, ellipsize = true)
        assertEquals(listOf(false, false, false, true), (0..3).map { out.getValue(it).bold })
    }

    @Test
    fun aShortLineDoesNotRunPastItsColumn() {
        val lines = listOf(line(0, 100f, 100f, "Item one", 3f), line(1, 140f, 100f, "Item two", 3f), line(2, 180f, 60f, "A long translated dish name here", 3f))
        fun widthOf(l: LaidLine) = measure(l.text, l.sizePx, l.bold, l.trackingEm)
        val open = layoutBlocks(lines, measure, 0f, 1000f).getValue(2)
        val bound = layoutBlocks(lines, measure, 0f, 1000f, ellipsize = true).getValue(2)
        assertTrue(widthOf(open) > 131f)
        assertTrue(widthOf(bound) <= 130.6f)
        assertFalse(bound.text.isEmpty())
    }
}
