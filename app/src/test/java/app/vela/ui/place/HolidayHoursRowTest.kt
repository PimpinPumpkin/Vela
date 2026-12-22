package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HolidayHoursRowTest {
    @Test fun aHolidayIsSplitFromItsTimes() {
        val r = HolidayHoursRow.of("Closed · Christmas Day")
        assertEquals("Closed", r.times)
        assertEquals("Christmas Day", r.holiday)
        assertEquals("Thanksgiving", HolidayHoursRow.of("Closed · Thanksgiving/Thanksgiving").holiday)
        assertNull(HolidayHoursRow.of("9 AM\u20139 PM").holiday)
    }

    @Test fun onlyTimesOfItsOwnConfirmAHoliday() {
        val week = HolidayHoursRow.week(
            listOf("9 AM\u20139 PM", "9 AM\u20135 PM · Christmas Eve", "Closed · Christmas Day", "9 AM\u20139 PM · Boxing Day", "9 AM\u20139 PM"),
        )
        assertEquals(listOf(false, true, true, false, false), week.map { it.confirmed })
        assertEquals("Boxing Day", week[3].holiday)
    }

    @Test fun everyTimeGetsItsMinutes() {
        assertEquals("7:00 AM\u201310:00 PM", HolidayHoursRow.withMinutes("7 AM\u201310 PM"))
        assertEquals("11:30 AM\u20132:00 PM", HolidayHoursRow.withMinutes("11:30 AM\u20132 PM"))
        assertEquals("7:00\u20139:00 PM", HolidayHoursRow.withMinutes("7\u20139 PM"))
        assertEquals("09:00\u201318:00", HolidayHoursRow.withMinutes("09:00\u201318:00"))
        assertEquals("Open 24 hours", HolidayHoursRow.withMinutes("Open 24 hours"))
    }

    @Test fun aWeekOfHolidaysAloneIsNotJudgedByItself() {
        assertFalse(HolidayHoursRow.week(listOf("9 AM\u20135 PM · New Year's Eve")).single().confirmed)
        assertTrue(HolidayHoursRow.week(listOf("Closed · New Year's Day")).single().confirmed)
    }
}
