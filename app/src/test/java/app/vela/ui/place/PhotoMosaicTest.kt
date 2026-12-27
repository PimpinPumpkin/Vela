package app.vela.ui.place

import app.vela.core.data.google.parse.PhotoChip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Photos tab's two-column mosaic and its chip list. */
class PhotoMosaicTest {
    @Test fun `every photo lands in exactly one column, in order within the column`() {
        val (l, r) = mosaicColumns(23)
        val all = (l + r).map { it.index }
        assertEquals((0 until 23).toList(), all.sorted())
        assertEquals(l.map { it.index }, l.map { it.index }.sorted())
        assertEquals(r.map { it.index }, r.map { it.index }.sorted())
    }

    @Test fun `the columns end within one tall tile of each other`() {
        for (n in listOf(1, 2, 3, 7, 20, 41, 100)) {
            val (l, r) = mosaicColumns(n)
            val diff = kotlin.math.abs(l.sumOf { it.ratio.toDouble() } - r.sumOf { it.ratio.toDouble() })
            assertTrue("n=$n diff=$diff", diff <= MOSAIC_RATIOS.max() + 1e-6)
        }
    }

    @Test fun `no photos give two empty columns and the first photo goes left`() {
        assertEquals(emptyList<MosaicCell>() to emptyList<MosaicCell>(), mosaicColumns(0))
        assertEquals(listOf(MosaicCell(0, MOSAIC_RATIOS[0])), mosaicColumns(1).first)
    }

    @Test fun `tabs without still photos are left out of the chips`() {
        fun c(t: String, l: String) = PhotoChip(t, l, null, false)
        val chips = listOf(c("CgIgAQ==", "All"), c("CgIgARICGAI=", "Latest"), c("CgIgARICCAQ=", "Videos"), c("CgIYIQ==", "Menu"), c("CgIgARICCAI=", "Street View"))
        assertEquals(listOf("All", "Latest", "Menu"), photoChipsToShow(chips).map { it.label })
        assertTrue(photoChipsToShow(null).isEmpty())
    }
}
