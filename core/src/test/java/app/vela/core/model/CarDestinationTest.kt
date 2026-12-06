package app.vela.core.model

import app.vela.core.model.CarDestination.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

class CarDestinationTest {
    private val home = SavedPlace("h", "Home source fixture", 38.555, -121.765)
    private val book = SavedPlace("b", "Reading Room", 38.545, -121.740)
    private val recent = SavedPlace("r", "Market Stop", 38.555, -121.745)

    @Test fun `both shortcuts at one door survive but other copies of that point do not`() {
        val work = home.copy(id = "w", name = "Work source fixture")
        val rows = listOf(CarDestination(Kind.HOME, home), CarDestination(Kind.WORK, work),
            CarDestination(Kind.SAVED, book), CarDestination(Kind.RECENT, recent))
        for (limit in 0..5) {
            assertEquals(rows.take(limit), CarDestination.suggestions(home, work,
                listOf(work, book), listOf(home, book.copy(name = "Old name"), recent, recent), limit))
        }
    }

    @Test fun `pins win short lists and equal names at different points keep their own targets`() {
        val pinned = book.copy(lat = 38.575, lng = -121.505, pinned = true)
        val unnamed = recent.copy(name = " ")
        val saved = listOf(unnamed, book, pinned)
        val recents = listOf(book.copy(name = "Old name"), recent)
        val expected = listOf(CarDestination(Kind.SAVED, pinned), CarDestination(Kind.SAVED, book),
            CarDestination(Kind.RECENT, recent))
        assertEquals(expected.take(1), CarDestination.suggestions(null, null, saved, recents, 1))
        assertEquals(expected, CarDestination.suggestions(null, null, saved, recents, 5))
    }
}
