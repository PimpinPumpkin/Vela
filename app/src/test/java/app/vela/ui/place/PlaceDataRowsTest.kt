package app.vela.ui.place

import app.vela.core.model.SpecialHoursRow
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceDataRowsTest {
    private val week24 = List(7) { "Day$it: Open 24 hours" }

    @Test fun specialTextUsesTheSharedTextOrTodaysLine() {
        assertEquals("Open 24 hours", PlaceDataRows.specialText(SpecialHoursRow("Emergency room", week24), 3))
        val mixed = SpecialHoursRow("Special hours", listOf("Monday: 9 AM-5 PM", "Tuesday: Closed"))
        assertEquals("9 AM-5 PM", PlaceDataRows.specialText(mixed, 0))
        assertEquals("Closed", PlaceDataRows.specialText(mixed, 1))
        // A day past the list falls back to the first line instead of crashing.
        assertEquals("9 AM-5 PM", PlaceDataRows.specialText(mixed, 6))
        assertNull(PlaceDataRows.specialText(SpecialHoursRow("Pharmacy", emptyList()), 0))
    }

    @Test fun aShortDatedListShowsTodaysDateElseTheNextUpcoming() {
        val holidays = SpecialHoursRow("Special hours", listOf("Dec 24: 9 AM-1 PM", "Dec 25: Closed", "Jan 1: Closed"))
        // Today is a listed date: that row, whatever the weekday index says.
        assertEquals("Closed", PlaceDataRows.specialText(holidays, 6, LocalDate.of(2026, 12, 25)))
        assertEquals("9 AM-1 PM", PlaceDataRows.specialText(holidays, 2, LocalDate.of(2026, 12, 24)))
        // Not listed: the first upcoming date (never lines[dayIndex]).
        assertEquals("Closed", PlaceDataRows.specialText(holidays, 1, LocalDate.of(2026, 12, 26)))
        assertEquals("9 AM-1 PM", PlaceDataRows.specialText(holidays, 5, LocalDate.of(2026, 12, 20)))
        // Day-first spelling too.
        val dayFirst = SpecialHoursRow("Special hours", listOf("26 December: Closed", "1 January: 10 AM-2 PM"))
        assertEquals("Closed", PlaceDataRows.specialText(dayFirst, 4, LocalDate.of(2026, 12, 26)))
    }

    @Test fun aShortWeekdayListIsMatchedByNameNotIndex() {
        val two = SpecialHoursRow("Special hours", listOf("Friday: 9 AM-1 PM", "Saturday: Closed"))
        assertEquals("Closed", PlaceDataRows.specialText(two, 5, LocalDate.of(2026, 11, 28)))
        assertEquals("9 AM-1 PM", PlaceDataRows.specialText(two, 0, LocalDate.of(2026, 11, 23))) // no Monday: first line
        // The old code read lines[1] ("Closed") for dayIndex 1 of a list with no Tuesday.
        assertEquals("9 AM-1 PM", PlaceDataRows.specialText(two, 1, LocalDate.of(2026, 11, 24)))
    }

    @Test fun specialLinesReadLabelThenText() {
        val rows = listOf(SpecialHoursRow("Emergency room", week24), SpecialHoursRow(" ", week24), SpecialHoursRow("Pharmacy", emptyList()))
        assertEquals(listOf("Emergency room" to "Open 24 hours"), PlaceDataRows.specialLines(rows, 0))
    }

    @Test fun readsOpenOnlyForOpenText() {
        assertTrue(PlaceDataRows.readsOpen("Open 24 hours"))
        assertTrue(PlaceDataRows.readsOpen("  open until 9 PM"))
        assertFalse(PlaceDataRows.readsOpen("Closed"))
        assertFalse(PlaceDataRows.readsOpen("9 AM-5 PM"))
    }

    @Test fun sourcesListOnlyFallbackFieldsOfTheBlockWithoutRepeats() {
        val src = mapOf("hours" to "Apple Maps", "statusText" to "Apple Maps", "phone" to "Bing", "rating" to "Bing")
        assertEquals(listOf("Apple Maps"), PlaceDataRows.sourcesFor(src, PlaceDataRows.HOURS_KEYS))
        assertEquals(listOf("Bing"), PlaceDataRows.sourcesFor(src, PlaceDataRows.CONTACT_KEYS))
        assertEquals(listOf("Bing"), PlaceDataRows.sourcesFor(src, PlaceDataRows.REVIEW_KEYS))
        assertEquals(emptyList<String>(), PlaceDataRows.sourcesFor(emptyMap(), PlaceDataRows.HOURS_KEYS))
    }

}
