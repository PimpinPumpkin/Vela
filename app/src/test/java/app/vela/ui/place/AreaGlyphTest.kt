package app.vela.ui.place

import app.vela.core.area.WeatherIconKind
import app.vela.core.weather.Sky
import app.vela.core.weather.SkyPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

/** Each month kind draws its own color glyph: the code it maps to comes back as the same sky. */
class AreaGlyphTest {
    @Test fun everyKindHasItsOwnSky() {
        val want = mapOf(
            WeatherIconKind.SUNNY to Sky.CLEAR, WeatherIconKind.PARTLY_CLOUDY to Sky.PARTLY,
            WeatherIconKind.CLOUDY to Sky.CLOUDY, WeatherIconKind.RAIN to Sky.RAIN, WeatherIconKind.SNOW to Sky.SNOW,
        )
        for ((kind, sky) in want) assertEquals(kind.name, sky, SkyPolicy.skyFor(areaGlyphCode(kind), null))
    }
}
