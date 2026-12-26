package app.vela.core.hotel

import app.vela.core.data.google.GoogleResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HotelFeaturedTest {
    private fun fixture(name: String) = GoogleResponse.parse(
        checkNotNull(HotelFeaturedTest::class.java.getResource("/hotel/$name")) { "missing fixture $name" }.readText(),
    )

    @Test fun featuredAreTheFirstThreeFreeCancellationRowsInReplyOrder() {
        val r = checkNotNull(HotelRatesParser.parse(fixture("rio_rates.json"), "0x9bd504ebad3535:0xc43279b7a54be108"))
        assertEquals(setOf("Booking.com", "Expedia.ca", "Hotels.com"), r.rates.filter { it.featured }.map { it.partner }.toSet())
        assertTrue(r.rates.filter { it.featured }.all { it.freeCancellation })
    }

    @Test fun noMoreThanThreeAreFeatured() {
        val r = checkNotNull(HotelRatesParser.parse(fixture("sf_rates.json"), "0x8085808f73796d7f:0x7fe5d8ff291b36d6"))
        assertTrue(r.rates.count { it.featured } <= 3)
    }

    @Test fun theHeaderLinesComeFromTheDetailsReply() {
        val r = checkNotNull(HotelRatesParser.parse(fixture("rio_header.json"), "0x9bd504ebad3535:0xc43279b7a54be108"))
        assertEquals("5-star hotel", r.starLine)
        assertEquals("Upmarket beachfront hotel with dining", r.tagline)
    }
}
