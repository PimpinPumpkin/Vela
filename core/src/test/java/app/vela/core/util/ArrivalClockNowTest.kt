package app.vela.core.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** The zone suffix shows only when the destination's offset at ARRIVAL differs from the phone's offset NOW . */
class ArrivalClockNowTest {
    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).toEpochSecond(ZoneOffset.UTC) * 1000L
    private val names: ShortName = { id, ms, _ -> if (id == "America/New_York" && ZoneId.of(id).rules.isDaylightSavings(java.time.Instant.ofEpochMilli(ms))) "EDT" else null }
    private fun suffix(arrival: Long, dest: String, phone: String, now: Long = arrival) =
        ArrivalClock.format(arrival, PlaceZone(dest, null), ZoneId.of(phone), true, Locale.US, names, now).suffix

    @Test fun phoenixToNewYorkShowsTheZone() {
        // A Phoenix phone (UTC-7 all year) arriving in New York in July (UTC-4).
        assertEquals("EDT", suffix(ms(2026, 7, 15, 20, 0), "America/New_York", "America/Phoenix"))
        // In January the offsets are -7 and -5: still different, and the zone has no name here, so the GMT form.
        assertEquals("GMT-5", suffix(ms(2027, 1, 15, 20, 0), "America/New_York", "America/Phoenix"))
    }

    @Test fun newYorkToNewYorkHasNoSuffixInSummerOrWinter() {
        assertNull(suffix(ms(2026, 7, 15, 20, 0), "America/New_York", "America/New_York"))
        assertNull(suffix(ms(2027, 1, 15, 20, 0), "America/New_York", "America/New_York"))
    }

    @Test fun thePhoneOffsetIsReadNowNotAtArrival() {
        // Clocks go back in New York at 06:00 UTC on 2026-11-01. Leaving on Oct 31 (EDT, -4) and arriving on Nov 1 noon UTC (EST, -5):
        // the destination's offset at arrival (-5) differs from the phone's now (-4), so the suffix shows.
        val now = ms(2026, 10, 31, 12, 0)
        val arrival = ms(2026, 11, 1, 12, 0)
        assertEquals("GMT-5", suffix(arrival, "America/New_York", "America/New_York", now))
        // Read at arrival, as before, the two agree and there is no suffix.
        assertNull(suffix(arrival, "America/New_York", "America/New_York"))
    }

    @Test fun parisFromATokyoPhoneAndLondonFromAParisPhone() {
        assertEquals("GMT+1", suffix(ms(2026, 12, 15, 12, 0), "Europe/Paris", "Asia/Tokyo"))
        assertNull(suffix(ms(2026, 12, 15, 12, 0), "Europe/Paris", "Europe/Paris"))
    }
}
