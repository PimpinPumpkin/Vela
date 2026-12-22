package app.vela.core.hotel

import app.vela.core.data.google.GoogleResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PriceCurrencyTest {
    private val rioId = "0x9bd504ebad3535:0xc43279b7a54be108"
    private val raw = checkNotNull(PriceCurrencyTest::class.java.getResource("/hotel/rio_rates.json")).readText()

    private fun parse(text: String) = checkNotNull(HotelRatesParser.parse(GoogleResponse.parse(text), rioId))

    @Test fun readsTheMarkOfAPriceText() {
        assertEquals("CA$", PriceCurrency.of("CA$1,027"))
        assertEquals("$", PriceCurrency.of("$232"))
        assertEquals("€", PriceCurrency.of("€121"))
        assertEquals("£", PriceCurrency.of("£1,204.50"))
        assertEquals("CHF", PriceCurrency.of("CHF 105"))
        assertEquals("kr", PriceCurrency.of("1 200 kr"))
        assertNull(PriceCurrency.of("1,027"))
        assertNull(PriceCurrency.of(null))
    }

    @Test fun theDominantMarkWinsAndATieGoesToThePreferredOne() {
        assertEquals("€", PriceCurrency.dominant(listOf("$", "€", "€")))
        assertEquals("$", PriceCurrency.dominant(listOf("€", "$"), prefer = "$"))
        assertEquals("€", PriceCurrency.dominant(listOf("€", "$"), prefer = "£"))
        assertNull(PriceCurrency.dominant(listOf(null, null)))
        assertTrue(PriceCurrency.fits("1,027", "€"))
        assertFalse(PriceCurrency.fits("$99", "€"))
    }

    @Test fun aPartnerRowInAnotherCurrencyNeverReachesTheScreen() {
        val before = parse(raw)
        // Two partners quote in euros, the rest and the headline in the reply's currency.
        val mixed = parse(raw.replace("CA$1,025", "€950").replace("CA$1,077", "€1,000"))
        assertTrue(mixed.rates.size < before.rates.size)
        assertTrue(mixed.rates.all { it.perNight.startsWith("CA$") })
        assertTrue(mixed.rates.all { it.withTaxes == null || it.withTaxes!!.startsWith("CA$") })
        assertTrue(mixed.from!!.startsWith("CA$"))
    }

    @Test fun aHeadlineFigureInAnotherCurrencyIsReplacedByTheCheapestKeptRow() {
        val before = parse(raw)
        val mixed = parse(raw.replace(before.from!!, "US$99"))
        assertTrue(mixed.rates.all { it.perNight.startsWith("CA$") })
        assertEquals(mixed.rates.first().perNight, mixed.from)
    }
}
