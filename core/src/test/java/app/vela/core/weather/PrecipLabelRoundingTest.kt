package app.vela.core.weather

import org.junit.Assert.assertEquals
import org.junit.Test

class PrecipLabelRoundingTest {
    private fun label(p: Double?, s: Double?, imperial: Boolean) = WeatherPolicy.precipLabel(p, s, imperial)

    @Test fun amountsThatRoundToZeroInInchesAreDry() {
        val dry = WeatherPolicy.PrecipLabel(WeatherPolicy.PrecipKind.DRY, "")
        // 0.1 cm of snow is 0.04 in and 0.1 mm of rain 0.004 in: neither may read "0.0 in" / "0.00 in".
        assertEquals(dry, label(0.0, 0.1, true))
        assertEquals(dry, label(0.1, 0.0, true))
        // The same amounts in metric still show.
        assertEquals(WeatherPolicy.PrecipLabel(WeatherPolicy.PrecipKind.SNOW, "0.1 cm"), label(0.0, 0.1, false))
        assertEquals(WeatherPolicy.PrecipLabel(WeatherPolicy.PrecipKind.RAIN, "0.1 mm"), label(0.1, 0.0, false))
        // Snow too small for inches falls through to the rain that is shown.
        assertEquals(WeatherPolicy.PrecipLabel(WeatherPolicy.PrecipKind.RAIN, "0.04 in"), label(1.0, 0.1, true))
        // The smallest amounts that do show in inches.
        assertEquals(WeatherPolicy.PrecipLabel(WeatherPolicy.PrecipKind.SNOW, "0.1 in"), label(0.0, 0.2, true))
        assertEquals(WeatherPolicy.PrecipLabel(WeatherPolicy.PrecipKind.RAIN, "0.01 in"), label(0.2, 0.0, true))
    }
}
