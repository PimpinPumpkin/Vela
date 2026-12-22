package app.vela.core.weather

import app.vela.core.weather.ConditionLevels.Tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConditionLevelsTest {
    private fun uv(v: Double) = ConditionLevels.uv(v).let { it.word to it.tone }
    private fun water(v: Double) = ConditionLevels.water(v).let { it.word to it.tone }
    private fun wind(v: Double) = ConditionLevels.wind(v).let { it.word to it.tone }

    @Test fun uvBandBoundaries() {
        assertEquals("Low" to Tone.GREEN, uv(0.0))
        assertEquals("Low" to Tone.GREEN, uv(2.0))
        assertEquals("Moderate" to Tone.AMBER, uv(3.0))
        assertEquals("Moderate" to Tone.AMBER, uv(5.0))
        assertEquals("High" to Tone.ORANGE, uv(6.0))
        assertEquals("High" to Tone.ORANGE, uv(7.0))
        assertEquals("Very high" to Tone.RED, uv(8.0))
        assertEquals("Very high" to Tone.RED, uv(10.0))
        assertEquals("Extreme" to Tone.RED, uv(11.0))
        assertEquals("Extreme" to Tone.RED, uv(15.0))
    }

    @Test fun uvWordFollowsTheRoundedIndexTheRowPrints() {
        assertEquals("UV 3 · Moderate", SeaWind.uvLabel(2.6, true))
        assertEquals("Low", ConditionLevels.uv(2.4).word)
    }

    @Test fun waterBandBoundaries() {
        assertEquals("cold" to Tone.TEAL, water(-1.0))
        assertEquals("cold" to Tone.TEAL, water(13.0))
        assertEquals("cool" to Tone.TEAL, water(14.0))
        assertEquals("cool" to Tone.TEAL, water(19.0))
        assertEquals("mild" to Tone.GREEN, water(20.0))
        assertEquals("mild" to Tone.GREEN, water(24.0))
        assertEquals("warm" to Tone.AMBER, water(25.0))
        assertEquals("warm" to Tone.AMBER, water(28.0))
        assertEquals("very warm" to Tone.ORANGE, water(29.0))
        assertEquals("very warm" to Tone.ORANGE, water(33.0))
    }

    @Test fun windBandBoundaries() {
        assertEquals("light" to Tone.GREEN, wind(0.0))
        assertEquals("light" to Tone.GREEN, wind(11.0))
        assertEquals("moderate" to Tone.AMBER, wind(12.0))
        assertEquals("moderate" to Tone.AMBER, wind(28.0))
        assertEquals("strong" to Tone.ORANGE, wind(29.0))
        assertEquals("strong" to Tone.ORANGE, wind(49.0))
        assertEquals("gale" to Tone.RED, wind(50.0))
        assertEquals("gale" to Tone.RED, wind(90.0))
    }

    @Test fun smallWordsUnderTheValues() {
        assertEquals(listOf("Cold water", "Cool water", "Mild water", "Warm water", "Very warm water"),
            listOf(5.0, 15.0, 22.0, 27.0, 30.0).map { ConditionLevels.water(it).label })
        assertEquals(listOf("Light breeze", "Moderate breeze", "Strong wind", "Gale"),
            listOf(5.0, 20.0, 40.0, 60.0).map { ConditionLevels.wind(it).label })
        assertEquals(listOf("Low", "Moderate", "High", "Very high", "Extreme"),
            listOf(1.0, 4.0, 7.0, 9.0, 12.0).map { ConditionLevels.uv(it).label })
    }

    @Test fun itemsCarryLevelAndSpokenWord() {
        val s = SeaConditions(27.0, 27.0, 27.0, null, null, null, null, 0.0, 0.0, windKmh = 5.0, windDirDeg = 0.0, uv = 4.0)
        val items = SeaWind.items(s, SeaRowText.temp(27.0, false), false, SeaWind.FIT_ORDER.first())
        assertEquals("Water 27 degrees, warm", items[0].desc)
        assertEquals("Wind 5 km/h north, light", items[1].desc)
        assertEquals("UV index 4, moderate", items[2].desc)
        assertEquals(Tone.AMBER, items[0].level!!.tone)
        assertEquals("27°C", items[0].text)
    }

    @Test fun tempHasUnitLetterFollowingSetting() {
        assertEquals("27°C", SeaRowText.temp(27.2, false))
        assertEquals("81°F", SeaRowText.temp(27.2, true))
    }

    @Test fun todayRangePrintsOneValueWhenEqual() {
        assertEquals("27°C" to null, SeaRowText.todayRange(26.6, 27.4, false))
        assertEquals("24°C" to "27°C", SeaRowText.todayRange(24.0, 27.0, false))
        assertEquals("81°F" to null, SeaRowText.todayRange(27.0, 27.1, true))
        assertEquals("75°F" to "81°F", SeaRowText.todayRange(24.0, 27.0, true))
    }

    @Test fun offshoreDistanceFollowsUnitAndNearShore() {
        // 0.1 degree of longitude at the equator is about 11.1 km.
        assertEquals("11 km", SeaRowText.offshore(0.0, 0.0, 0.0, 0.1, false))
        assertEquals("7 mi", SeaRowText.offshore(0.0, 0.0, 0.0, 0.1, true))
        // 0.01 degree is about 1.1 km: near shore.
        assertNull(SeaRowText.offshore(0.0, 0.0, 0.0, 0.01, false))
        assertNull(SeaRowText.offshore(0.0, 0.0, 0.0, 0.017, true))
        assertEquals("2 km", SeaRowText.offshore(0.0, 0.0, 0.0, 0.019, false))
    }
}
