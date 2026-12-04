package app.vela.ui

import app.vela.R
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** The fuel chip says "Gas" in the US and Canada and "Petrol" in the UK, Ireland, Australia, New Zealand and
 *  similar, by the country the user is in; other languages keep their translated string. */
class FuelChipWordingTest {
    private val en = Locale.forLanguageTag("en-GB")

    @Test fun `an en-GB phone in New York says Gas`() {
        val us = Units.countryForLatLng(40.71, -74.0)
        assertEquals(R.string.cat_gas_gas, CategoryQuery.fuelLabel(en, us))
        assertEquals("Gas station", CategoryQuery.fuel(en, us))
    }

    @Test fun `petrol countries say Petrol`() {
        for (p in listOf(51.5 to -0.12, 53.35 to -6.26, -33.87 to 151.2, -36.85 to 174.76)) {
            assertEquals(R.string.cat_gas_petrol, CategoryQuery.fuelLabel(Locale.US, Units.countryForLatLng(p.first, p.second)))
        }
    }

    @Test fun `the US says Gas and other languages keep their string`() {
        assertEquals(R.string.cat_gas_gas, CategoryQuery.fuelLabel(en, Units.countryForLatLng(40.71, -74.0)))
        assertEquals(R.string.cat_gas, CategoryQuery.fuelLabel(Locale.GERMANY, "GB"))
    }

    @Test fun `no fix yet falls back to the locale region`() {
        assertEquals(R.string.cat_gas_petrol, CategoryQuery.fuelLabel(en, null))
        assertEquals(R.string.cat_gas_gas, CategoryQuery.fuelLabel(Locale.US, null))
    }
}
