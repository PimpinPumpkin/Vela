package app.vela.core.hotel

import app.vela.core.data.google.GoogleResponse
import org.junit.Assert.assertEquals
import org.junit.Test

/** The two figures a partner row shows (the rate, and "X with taxes + fees" under it) come from reply fields `[2]` and `[1]`. */
class HotelFeeLineTest {
    private fun rates(name: String, fid: String) = checkNotNull(
        HotelRatesParser.parse(
            GoogleResponse.parse(checkNotNull(HotelFeeLineTest::class.java.getResource("/hotel/$name")).readText()), fid,
        ),
    )

    @Test fun theRowCarriesRateAndTotalWithTaxes() {
        val r = rates("rio_rates.json", "0x9bd504ebad3535:0xc43279b7a54be108")
        val expedia = r.rates.first { it.partner == "Expedia.ca" }
        assertEquals("CA$1,027", expedia.perNight)
        assertEquals("CA$1,078", expedia.withTaxes)
    }
}
