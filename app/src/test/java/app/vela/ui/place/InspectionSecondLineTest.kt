package app.vela.ui.place

import app.vela.core.inspect.InspectionEntry
import app.vela.core.inspect.InspectionRecord
import org.junit.Assert.assertEquals
import org.junit.Test

/** The second line of the inspection row never ends in a bare separator when the source publishes no date or no authority. */
class InspectionSecondLineTest {
    private fun rec(authority: String, date: String) =
        InspectionRecord(authority, null, "x", "Eat Safe rating: 4 stars", null, date, listOf(InspectionEntry(date, "x", null, null)), null)

    @Test fun aDatedRecordShowsAuthorityAndMonth() {
        assertEquals("Delaware Division of Public Health · Oct 2026", FoodInspectionLogic.secondLine(rec("Delaware Division of Public Health", "2026-10-05")))
    }

    @Test fun anUndatedRecordShowsTheAuthorityAlone() {
        assertEquals("Brisbane City Council, Eat Safe Brisbane", FoodInspectionLogic.secondLine(rec("Brisbane City Council, Eat Safe Brisbane", "")))
    }

    @Test fun anEmptyAuthorityShowsTheDateAlone() {
        assertEquals("Oct 2026", FoodInspectionLogic.secondLine(rec(" ", "2026-10-05")))
    }
}
