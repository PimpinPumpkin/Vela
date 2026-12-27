package app.vela.ui.place

import app.vela.core.model.Review
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of the Reviews tab that need no screen (ReviewsTabUi.kt). */
class ReviewsTabUiTest {
    private val patio = Review("Ana", null, 4, "a week ago", "Loved the patio")

    @Test fun `closing the search lets go of its text`() {
        val f = ReviewFilter()
        f.searchOpen = true
        f.query = " patio "
        assertTrue(f.matches(patio))
        f.query = "fries"
        assertFalse(f.matches(patio))
        f.closeSearch()
        assertTrue(f.matches(patio))
    }

    @Test fun `every match of the search is bold`() {
        val t = emphasize("Patio here, patio there", "patio")
        assertEquals("Patio here, patio there", t.text)
        assertEquals(listOf(0 to 5, 12 to 17), t.spanStyles.map { it.start to it.end })
        assertTrue(emphasize("Patio", "").spanStyles.isEmpty())
    }

    @Test fun `an age is one number and unit`() {
        assertEquals(listOf(0 to "day", 6 to "day", 1 to "week", 4 to "week", 1 to "month", 11 to "month", 1 to "year", 2 to "year"),
            listOf(0L, 6, 7, 29, 30, 364, 365, 800).map(::reviewAgeParts))
    }

    @Test fun `the fourth picture counts itself among those not seen whole`() {
        assertNull(hiddenPhotos(4))
        assertEquals(2, hiddenPhotos(5))
    }
}
