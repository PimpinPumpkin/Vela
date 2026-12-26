package app.vela.core.hotel

import app.vela.core.data.google.GoogleResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HotelRatesParserTest {
    private fun fixture(name: String) = GoogleResponse.parse(
        checkNotNull(HotelRatesParserTest::class.java.getResource("/hotel/$name")) { "missing fixture $name" }.readText(),
    )

    private val rioId = "0x9bd504ebad3535:0xc43279b7a54be108"

    @Test fun readsTheStayAndThePartnerRows() {
        val r = checkNotNull(HotelRatesParser.parse(fixture("rio_rates.json"), rioId))
        assertEquals("2027-03-09", r.checkIn)
        assertEquals("2027-03-10", r.checkOut)
        assertEquals(2, r.guests)
        assertEquals("CA$797", r.from)
        assertEquals(11, r.rates.size)
        val booking = r.rates.first { it.partner == "Booking.com" }
        assertEquals("CA$1,025", booking.perNight)
        assertEquals("CA$1,079", booking.withTaxes)
        assertTrue(booking.freeCancellation)
        assertTrue(booking.url!!.startsWith("https://www.google.com/travel/lodging/clk?"))
        assertTrue(booking.logoUrl!!.startsWith("https://www.gstatic.com/travel-hotels/branding/"))
        assertFalse(r.rates.first { it.partner == "Super.com" }.freeCancellation)
    }

    @Test fun ratesAreOrderedByPriceAndTheLowestLeads() {
        val r = checkNotNull(HotelRatesParser.parse(fixture("rio_rates.json"), rioId))
        assertEquals("Super.com", r.rates.first().partner)
        assertEquals(r.from, r.rates.first().perNight)
        val amounts = r.rates.map { HotelRatesParser.amount(it.perNight) }
        assertEquals(amounts.sorted(), amounts)
    }

    @Test fun anotherPlacesNodeIsNeverUsed() {
        assertNull(HotelRatesParser.parse(fixture("rio_rates.json"), "0x1:0x2"))
    }

    @Test fun aSecondHotelParses() {
        val r = checkNotNull(HotelRatesParser.parse(fixture("sf_rates.json"), "0x8085808f73796d7f:0x7fe5d8ff291b36d6"))
        assertNotNull(r.from)
        assertTrue(r.rates.size >= 10)
        assertTrue(r.rates.any { it.partner == "Agoda" })
    }

    @Test fun aReplyWithoutRatesGivesNull() {
        assertNull(HotelRatesParser.parse(GoogleResponse.parse(")]}'\n[[\"q\",[[null,null,null,null,null,null,null,null,null,null,\"f\",null,null,null,[]]]]]"), null))
    }

    @Test fun theDatesAnswerReadsTheSameBlock() {
        val r = checkNotNull(HotelRatesParser.parseUpdate(fixture("rio_update.json"), rioId))
        assertEquals("2027-03-12", r.checkIn)
        assertEquals("2027-03-14", r.checkOut)
        assertEquals("CA$1,001", r.from)
        assertEquals(12, r.rates.size)
        assertNull(HotelRatesParser.parseUpdate(fixture("rio_update.json"), "0x1:0x2"))
    }

    @Test fun aStayWithNoRoomsKeepsItsDatesAndAnEmptyList() {
        val r = checkNotNull(HotelRatesParser.parseUpdate(fixture("rio_update_empty.json"), rioId))
        assertEquals("2027-03-12", r.checkIn)
        assertTrue(r.rates.isEmpty())
        assertNull(r.from)
    }

    @Test fun theRequestCarriesTheStayAndTheHotel() {
        val pb = HotelRatesRequest.pb(rioId, java.time.LocalDate.of(2027, 3, 12), java.time.LocalDate.of(2027, 3, 14))
        assertTrue("!17m10!1m3!1i2027!2i3!3i12!2m3!1i2027!2i3!3i14" in pb)
        assertTrue(pb.endsWith("!5m1!1s$rioId"))
        assertTrue("!15m1!1i2!" in pb)
        assertFalse('{' in pb)
    }
}
