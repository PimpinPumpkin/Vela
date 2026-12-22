package app.vela.ui.place

import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rows of a transit trip that takes days: the big two-line duration, the weekday range, the tab time, the title wording. */
class TransitFarRowTest {
    private val clock = java.time.format.DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val fri = LocalDateTime.of(2026, 12, 4, 9, 25)   // a Friday
    private val sun = LocalDateTime.of(2026, 12, 6, 22, 37)

    @Test fun `a multi-day trip shows the weekday after each end`() {
        assertEquals("9:25 AM (Fri) \u2013 10:37 PM (Sun)", transitRange(fri, sun, fri.toLocalDate(), clock, Locale.US))
    }

    @Test fun `a trip inside today shows no weekday`() {
        val dep = LocalDateTime.of(2026, 12, 4, 9, 25)
        val arr = LocalDateTime.of(2026, 12, 4, 10, 5)
        assertEquals("9:25 AM \u2013 10:05 AM", transitRange(dep, arr, dep.toLocalDate(), clock, Locale.US))
    }

    @Test fun `a trip leaving tomorrow shows weekdays even inside one day`() {
        val dep = LocalDateTime.of(2026, 12, 5, 9, 25)
        val arr = LocalDateTime.of(2026, 12, 5, 11, 0)
        assertEquals("9:25 AM (Sat) \u2013 11:00 AM (Sat)", transitRange(dep, arr, LocalDate.of(2026, 12, 4), clock, Locale.US))
    }

    @Test fun `duration of days reads two lines`() {
        assertEquals("2d" to "12h", splitDuration("2 days 12 hr"))
        assertEquals("2d" to "11h", splitDuration("2 d 11 h"))
        assertEquals("3d" to "3h", splitDuration("75 h"))
        assertEquals("1d" to "", splitDuration("1 day"))
        assertEquals("1h" to "31m", splitDuration("1 h 31 min"))
        assertEquals("28" to "min", splitDuration("28 min"))
        assertEquals(null, splitDuration("2 jours 5 h"))
    }

    @Test fun `the tab reads days for a trip of days`() {
        assertEquals("3 days", tabEta("2 days 12 hr"))
        assertEquals("3 days", tabEta("75 h"))
        assertEquals("3 days", tabEta("3 d 3 h"))
        assertEquals("33 h", tabEta("33 h"))
        assertEquals("33 h 5 min", tabEta("33 h 5 min"))
        assertEquals("31 days", tabEta("31 days"))
    }

    @Test fun `the title says Public transport outside the US`() {
        assertFalse(TransitTitle.usesPublicTransport(Locale.US))
        assertFalse(TransitTitle.usesPublicTransport(Locale.ENGLISH))
        assertTrue(TransitTitle.usesPublicTransport(Locale.UK))
        assertTrue(TransitTitle.usesPublicTransport(Locale.CANADA))
        assertTrue(TransitTitle.usesPublicTransport(Locale("en", "AU")))
        assertTrue(TransitTitle.usesPublicTransport(Locale("en", "IN")))
        assertFalse(TransitTitle.usesPublicTransport(Locale.GERMANY))
        assertFalse(TransitTitle.usesPublicTransport(Locale.CANADA_FRENCH))
    }
}
