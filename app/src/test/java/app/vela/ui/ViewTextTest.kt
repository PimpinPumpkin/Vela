package app.vela.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import app.vela.ui.theme.velaTypography
import app.vela.ui.theme.viewLineBoxPx
import kotlin.math.ceil
import kotlin.math.floor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words of buttons, chips and tabs stand on the pixel row an Android TextView gives them. */
class ViewTextTest {
    /** The baseline of a font line of [asc] + [desc] px in a box of [box] px (Compose's LineHeightStyle.Center), centered in [height] as Compose rounds it. */
    private fun composeBaseline(asc: Int, desc: Int, box: Int, height: Int): Int {
        val under = ceil((box - asc - desc) / 2.0).toInt()
        return floor((height - box) / 2.0 + 0.5).toInt() + box - (desc + under)
    }

    private fun viewBaseline(asc: Int, desc: Int, height: Int) = (height - asc - desc) / 2 + asc

    @Test fun `a centered label stands on TextView's pixel in a container of any height`() {
        for (px in 18..60) {
            val asc = Math.round(px * 0.966f)
            val desc = Math.round(px * 0.286f)
            val box = viewLineBoxPx(px.toFloat(), px * 20f / 14f)
            for (h in 90..140) assertEquals("size $px in $h", viewBaseline(asc, desc, h), composeBaseline(asc, desc, box, h))
        }
    }

    @Test fun `a box that differs from the line by an even number was one pixel low in an even button`() {
        assertEquals(43, viewBaseline(24, 7, 70)) // 14 sp in a 40 dp button at 280 dpi
        assertEquals(44, composeBaseline(24, 7, 35, 70))
        assertEquals(43, composeBaseline(24, 7, 36, 70))
        assertEquals(viewBaseline(24, 7, 63), composeBaseline(24, 7, 35, 63)) // right already at an odd height
    }

    @Test fun `only the label styles change, by one pixel at most`() {
        fun px(d: Density, t: Typography, style: (Typography) -> TextStyle) = with(d) { ceil(style(t).lineHeight.toPx()).toInt() }
        for (dpi in listOf(1.5f, 1.75f, 2f, 2.625f, 2.75f, 3f, 3.5f, 4f)) {
            val d = Density(dpi)
            val plain = velaTypography(FontFamily.Default, FontFamily.Default, ownSpacing = true)
            val centered = velaTypography(FontFamily.Default, FontFamily.Default, ownSpacing = true, density = d)
            listOf<(Typography) -> TextStyle>({ it.labelLarge }, { it.labelMedium }, { it.titleSmall }).forEach { s ->
                val by = px(d, centered, s) - px(d, plain, s)
                assertTrue("$dpi: $by", by == 0 || by == 1)
                assertEquals(s(plain).fontSize, s(centered).fontSize)
            }
            assertEquals(plain.bodyMedium, centered.bodyMedium)
            assertEquals(plain.titleLarge, centered.titleLarge)
        }
    }
}
