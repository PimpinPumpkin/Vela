package app.vela.core.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** The arrival clock in the destination's zone with Google's suffix rule. */
class ArrivalClockTest {
    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).toEpochSecond(ZoneOffset.UTC) * 1000L
    private fun zone(id: String) = PlaceZone(id, null)
    // The JDK may print a narrow no-break space before AM/PM; the text is compared with plain spaces.
    // An en-US ICU stand-in: North American short names, nothing for the rest (those print the GMT form).
    private val icu: ShortName = { id, ms, _ ->
        val na = id.startsWith("America/") && id !in setOf("America/Sao_Paulo")
        val dst = ZoneId.of(id).rules.isDaylightSavings(java.time.Instant.ofEpochMilli(ms))
        if (!na) null else when (ZoneId.of(id).rules.getStandardOffset(java.time.Instant.ofEpochMilli(ms)).totalSeconds / 3600) {
            -5 -> if (dst) "EDT" else "EST"; -6 -> if (dst) "CDT" else "CST"; -8 -> if (dst) "PDT" else "PST"; else -> null
        }
    }
    private fun text(arrival: Long, dest: PlaceZone?, phone: String, use24h: Boolean = false) =
        ArrivalClock.format(arrival, dest, ZoneId.of(phone), use24h, Locale.US, icu).text.replace('\u202f', ' ').replace('\u00a0', ' ')

    @Test fun sanFranciscoFromAnEasternPhone() {
        // 08:44 UTC on Nov 30 is 12:44 AM in San Francisco (the sf1 frame reads "12:44 AM PST").
        assertEquals("12:44 AM PST", text(ms(2026, 11, 30, 8, 44), zone("America/Los_Angeles"), "America/New_York"))
    }

    @Test fun newYorkFromAPacificPhone() {
        assertEquals("3:44 AM EST", text(ms(2026, 11, 30, 8, 44), zone("America/New_York"), "America/Los_Angeles"))
    }

    @Test fun tokyoPrintsGmtPlusNine() {
        assertEquals("5:29 PM GMT+9", text(ms(2026, 11, 30, 8, 29), zone("Asia/Tokyo"), "UTC"))
    }

    @Test fun parisPrintsGmtPlusOneInWinterAndPlusTwoInSummer() {
        assertEquals("9:34 AM GMT+1", text(ms(2026, 11, 30, 8, 34), zone("Europe/Paris"), "UTC"))
        assertEquals("10:34 AM GMT+2", text(ms(2026, 7, 15, 8, 34), zone("Europe/Paris"), "UTC"))
    }

    @Test fun londonFromALondonPhoneHasNoSuffix() {
        assertEquals("9:06 AM", text(ms(2026, 11, 30, 9, 6), zone("Europe/London"), "Europe/London"))
        assertEquals("10:06 AM", text(ms(2026, 7, 15, 9, 6), zone("Europe/London"), "Europe/London"))
    }

    @Test fun londonFromAUtcPhoneInWinterHasNoSuffix() {
        // The lon1 frames: the emulator ran on UTC, London was on the same offset.
        assertEquals("9:06 AM", text(ms(2026, 11, 30, 9, 6), zone("Europe/London"), "UTC"))
    }

    @Test fun aDaylightChangeBetweenNowAndArrivalMovesTheClockAndTheSuffix() {
        // Europe moves clocks forward at 01:00 UTC on 2027-03-28. A UTC phone reads Paris at GMT+1 before it and GMT+2 after.
        assertEquals("12:30 AM GMT+1", text(ms(2027, 3, 27, 23, 30), zone("Europe/Paris"), "UTC"))
        assertEquals("3:30 AM GMT+2", text(ms(2027, 3, 28, 1, 30), zone("Europe/Paris"), "UTC"))
    }

    @Test fun usDaylightNameAndHalfHourOffset() {
        assertEquals("5:00 AM PDT", text(ms(2026, 7, 15, 12, 0), zone("America/Los_Angeles"), "UTC"))
        assertEquals("5:30 PM GMT+5:30", text(ms(2026, 11, 30, 12, 0), zone("Asia/Kolkata"), "UTC"))
    }

    @Test fun twentyFourHourLocale() {
        assertEquals("00:44 PST", text(ms(2026, 11, 30, 8, 44), zone("America/Los_Angeles"), "America/New_York", use24h = true))
        assertEquals("17:29 GMT+9", text(ms(2026, 11, 30, 8, 29), zone("Asia/Tokyo"), "UTC", use24h = true))
    }

    @Test fun unknownDestinationKeepsThePhoneClockWithNoSuffix() {
        assertEquals("3:44 AM", text(ms(2026, 11, 30, 8, 44), null, "America/New_York"))
    }

    @Test fun newYorkVancouverAndCentralTakeTheNorthAmericanShortNames() {
        val winter = ms(2026, 11, 30, 15, 0)
        val summer = ms(2026, 7, 15, 15, 0)
        assertEquals("10:00 AM EST", text(winter, zone("America/New_York"), "UTC"))
        assertEquals("9:00 AM CST", text(winter, zone("America/Chicago"), "UTC"))
        assertEquals("7:00 AM PST", text(winter, zone("America/Los_Angeles"), "UTC"))
        assertEquals("11:00 AM EDT", text(summer, zone("America/New_York"), "UTC"))
        assertEquals("10:00 AM CDT", text(summer, zone("America/Chicago"), "UTC"))
        assertEquals("8:00 AM PDT", text(summer, zone("America/Los_Angeles"), "UTC"))
    }

    @Test fun gmtFormHasNoLeadingZeroOrEmptyMinutes() {
        assertEquals("5:30 PM GMT+5:30", text(ms(2026, 11, 30, 12, 0), zone("Asia/Kolkata"), "UTC"))
        assertEquals("9:00 AM GMT-3", text(ms(2026, 11, 30, 12, 0), zone("America/Sao_Paulo"), "UTC"))
    }

    @Test fun londonInSummerFromANonUkPhoneUsesWhatTheJvmNameGives() {
        // UNPROVEN against Google: no frame shows London in summer from a phone outside the UK. The JVM's own name is "BST" or "GMT+1".
        val r = ArrivalClock.format(ms(2026, 7, 15, 9, 6), zone("Europe/London"), ZoneId.of("UTC"), false, Locale.US)
        assertEquals(true, r.suffix in setOf("BST", "GMT+1"))
    }
}
