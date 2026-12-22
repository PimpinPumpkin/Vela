package app.vela.core.placedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Photos tab's tiles made from the gallery's own categories and dates. */
class PhotoGroupsTest {
    @Test fun `Latest first, then food and vibe, and only categories that hold a photo`() {
        val categories = listOf("Exterior", "Vibe", null, "Food & drink", "Vibe")
        val dates = listOf("2024-01-05", null, "2025-03-09", "2024-11-30", "2024-01-05")
        val g = PhotoGroups.chips(categories, dates, 5)
        assertEquals(listOf("Latest", "Food & drink", "Vibe", "Exterior"), g.map { it.label })
        assertEquals(listOf(2, 3, 0, 4), g.first().indices) // newest first, ties keep their order, undated photos left out
        assertEquals(listOf(1, 4), g[2].indices)
    }

    @Test fun `no Latest without a readable date and no tiles without a category`() {
        assertEquals(listOf("Vibe"), PhotoGroups.chips(listOf("Vibe", null), listOf(null, "May 2026"), 2).map { it.label })
        assertTrue(PhotoGroups.chips(listOf(null, null), listOf("2024-01-05", "2024-02-05"), 2).isEmpty())
        assertTrue(PhotoGroups.chips(emptyList(), emptyList(), 0).isEmpty())
    }
}
