package app.vela.parking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sign wording from real street signs (DC, Chicago, Cambridge, Stanford, Quebec), parsed field by field. */
class SignParserTest {
    private val weekdays = listOf("MON", "TUE", "WED", "THU", "FRI")

    @Test fun dcTwoHourWithWindowsAndNoTimeLimit() {
        val s = SignParser.parse("2 HOUR PARKING 9:30AM-4PM MONDAY-FRIDAY 7:00AM-6:30PM SATURDAY NO TIME LIMIT PARKING 6:30PM-10PM MON-SAT PAY TO PARK")
        assertEquals(120, s.limitMin)
        assertEquals(listOf("09:30-16:00", "07:00-18:30", "18:30-22:00"), s.windows)
        assertEquals(weekdays + "SAT", s.days)
        assertTrue(s.pay)
        assertFalse("NO TIME LIMIT PARKING is not a no-parking sign", s.noParking)
    }

    @Test fun noStandingWindowsShareOneMeridiem() {
        val s = SignParser.parse("TOW AWAY NO STANDING OR PARKING 7AM-9:30AM 4PM-6:30PM MONDAY-FRIDAY")
        assertEquals(listOf("07:00-09:30", "16:00-18:30"), s.windows)
        assertEquals(weekdays, s.days)
        assertNull(s.limitMin)
    }

    @Test fun firstHourOfARangeTakesTheOppositeHalfWhenLarger() {
        assertEquals(listOf("09:00-17:00"), SignParser.windows("LOADING ZONE 9-5PM"))
        assertEquals(listOf("07:00-09:00"), SignParser.windows("NO PARKING 7-9 AM"))
    }

    @Test fun permitAndStreetCleaning() {
        val s = SignParser.parse("TOW ZONE NO PARKING STREET CLEANING 8 AM TO 2 PM SECOND MONDAY EACH MONTH PARKING BY PERMIT ONLY EXCEPT SUNDAYS")
        assertTrue(s.noParking && s.permit)
        assertEquals(listOf("08:00-14:00"), s.windows)
        assertEquals(listOf("MON", "SUN"), s.days)
    }

    @Test fun quebecTwentyFourHourClock() {
        val s = SignParser.parse("P 60 min 9h-12h 13h30-17h LUN A VEN")
        assertEquals(60, s.limitMin)
        assertEquals(listOf("09:00-12:00", "13:30-17:00"), s.windows)
        assertEquals(weekdays, s.days)
    }

    @Test fun minutesWordsAndHalfHours() {
        assertEquals(30, SignParser.limit("30 MINUTE PARKING"))
        assertEquals(15, SignParser.limit("15 MIN PARKING ZONE"))
        assertEquals(120, SignParser.limit("TWO HOUR PARKING 9AM-10PM"))
        assertEquals(30, SignParser.limit("1/2 HOUR PARKING"))
    }

    @Test fun aMisreadHourDoesNotHideALaterGoodOne() {
        assertEquals(120, SignParser.limit("19 HOUR PARKING ... 2 HOUR PARKING"))
        assertNull(SignParser.limit("24 HOUR PARKING"))
    }

    @Test fun zoneAndPhoneNumbersAreNotHours() {
        assertTrue(SignParser.windows("PAY AT PAY BOX ZONE 437 218 CALL 311 730-7100").isEmpty())
        assertEquals(listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"), SignParser.days("WEEKDAYS FREE WEEKENDS PAY"))
        assertTrue(SignParser.days("EACH MONTH").isEmpty())
    }

    @Test fun midnightAndNoon() {
        assertEquals(listOf("18:00-00:00"), SignParser.windows("PAY meters 6PM to 12midnight"))
        assertEquals(listOf("10:00-00:00"), SignParser.windows("LOADING ZONE 10AM-12AM"))
    }
}
