package app.vela.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosingTimeTest {

    @Test fun parsesEnglish12h() {
        assertEquals(21 * 60, ClosingTime.closingMinuteOfDay("Open ⋅ Closes 9 PM", true))
    }

    @Test fun parsesMinutes() {
        assertEquals(19 * 60 + 30, ClosingTime.closingMinuteOfDay("Open ⋅ Closes 7:30 PM", true))
    }

    @Test fun parses24hLocales() {
        assertEquals(19 * 60, ClosingTime.closingMinuteOfDay("Ouvert ⋅ Ferme à 19:00", true))
        assertEquals(19 * 60, ClosingTime.closingMinuteOfDay("Geöffnet ⋅ Schließt um 19:00", true))
    }

    @Test fun closesSoonStillFindsTheTime() {
        assertEquals(21 * 60, ClosingTime.closingMinuteOfDay("Open ⋅ Closes soon ⋅ 9 PM", true))
    }

    @Test fun midnightClosingIsTonight() {
        // 1440, not 0 — must stay later than any same-day arrival in plain arithmetic.
        assertEquals(24 * 60, ClosingTime.closingMinuteOfDay("Open ⋅ Closes 12 AM", true))
        assertEquals(24 * 60, ClosingTime.closingMinuteOfDay("Ouvert ⋅ Ferme à 00:00", true))
    }

    @Test fun noonPmIsNoon() {
        assertEquals(12 * 60, ClosingTime.closingMinuteOfDay("Open ⋅ Closes 12 PM", true))
    }

    @Test fun closedPlaceNeverParses() {
        // A closed status carries an OPENING time; parsing it as a closing is the failure mode.
        assertNull(ClosingTime.closingMinuteOfDay("Closed ⋅ Opens 9 AM", false))
        assertNull(ClosingTime.closingMinuteOfDay("Closed ⋅ Opens 9 AM", null))
    }

    @Test fun open24HoursHasNoClosing() {
        assertNull(ClosingTime.closingMinuteOfDay("Open 24 hours", true))
    }

    @Test fun nullAndBlankStatus() {
        assertNull(ClosingTime.closingMinuteOfDay(null, true))
        assertNull(ClosingTime.closingMinuteOfDay("Open", true))
    }

    @Test fun googlesNarrowSpaceBeforePm() {
        // What the search reply carries (Davis, 2026-12): U+202F between the hour and AM or PM.
        assertEquals(21 * 60, ClosingTime.closingMinuteOfDay("Open · Closes 9\u202FPM", true))
    }

    @Test fun aClosedPlacesOpeningTime() {
        assertEquals(6 * 60, ClosingTime.openingMinuteOfDay("Closed · Opens 6\u202FAM", false))
        assertEquals(7 * 60 + 30, ClosingTime.openingMinuteOfDay("Closed · Opens 7:30\u202FAM", false))
        assertEquals(12 * 60, ClosingTime.openingMinuteOfDay("Closed · Opens 12\u202FPM", false))
        assertEquals(0, ClosingTime.openingMinuteOfDay("Closed · Opens 12 AM", false))
        assertEquals(6 * 60, ClosingTime.openingMinuteOfDay("Fermé · Ouvre à 06:00", false))
        // An open place's times are closings; no time at all is null.
        assertNull(ClosingTime.openingMinuteOfDay("Open · Closes 9 PM", true))
        assertNull(ClosingTime.openingMinuteOfDay("Closed", false))
        assertNull(ClosingTime.openingMinuteOfDay(null, false))
    }

    @Test fun theTimesInAnHoursLine() {
        assertEquals(listOf(7 * 60, 19 * 60), ClosingTime.minutesIn("Thursday: 7\u202FAM–7\u202FPM"))
        assertEquals(listOf(7 * 60 + 30, 18 * 60), ClosingTime.minutesIn("jeudi: 07:30–18:00"))
        assertEquals(listOf(0, 0), ClosingTime.minutesIn("00:00–00:00"))
        assertEquals(emptyList<Int>(), ClosingTime.minutesIn("Thursday: Open 24 hours"))
        // A letter after "am" makes it a word: Portuguese "amanhã" (tomorrow) is not AM.
        assertEquals(listOf(12 * 60), ClosingTime.minutesIn("Fechado · Abre às 12:00 amanhã"))
        assertEquals(listOf(7 * 60), ClosingTime.minutesIn("Opens 7 a.m. Tue"))
    }

    @Test fun aWordAfterTheTimeNamesAnotherDay() {
        assertTrue(ClosingTime.namesAnotherDay("Closed · Opens 7\u202FAM Tue"))
        assertTrue(ClosingTime.namesAnotherDay("Fechado · Abre às 12:00 amanhã"))
        assertFalse(ClosingTime.namesAnotherDay("Closed · Opens 7\u202FAM"))
        assertFalse(ClosingTime.namesAnotherDay("Fermé · Ouvre à 07:00"))
        assertFalse(ClosingTime.namesAnotherDay("Closed"))
        assertFalse(ClosingTime.namesAnotherDay(null))
    }
}
