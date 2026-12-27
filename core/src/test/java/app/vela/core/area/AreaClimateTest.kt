package app.vela.core.area

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AreaClimateTest {
    // Trimmed from the measured Search widget reply (sources.md): temperatures and rainfall.
    private val searchHydrated = """
        {"x":[["Temperatures",10,[["Jan",["3°",3],["0°",0],["7°",7],"January's average high is 7 degrees Celsius, average low is 0 degrees Celsius"],["Feb",["5°",5],["1°",1],["9°",9],"February text"],["Mar",["7°",7],["3°",3],["11°",11],"March text"],["Apr",["10°",10],["5°",5],["15°",15],"April text"],["May",["13°",13],["8°",8],["18°",18],"May text"],["Jun",["16°",16],["10°",10],["21°",21],"June text"],["Jul",["18°",18],["12°",12],["24°",24],"July text"],["Aug",["18°",18],["12°",12],["25°",25],"August text"],["Sep",["15°",15],["10°",10],["21°",21],"September text"],["Oct",["11°",11],["6°",6],["15°",15],"October text"],["Nov",["6°",6],["3°",3],["10°",10],"November text"],["Dec",["3°",3],["0°",0],["6°",6],"December text"]],"Lows","Highs","(°C)","Average temperatures by month"]],
        ["Rainfall",10,["Days",[[null,101.6]]],[[["Jan",["201.6",201.6],16,"January rain"],["Feb",["134.1",134.1],13,"February rain"],["Mar",["147.3",147.3],15,"March rain"],["Apr",["113.1",113.1],12,"April rain"],["May",["92.4",92.4],10,"May rain"],["Jun",["67.4",67.4],8,"June rain"],["Jul",["41.4",41.4],4,"July rain"],["Aug",["44.7",44.7],4,"August rain"],["Sep",["79.6",79.6],8,"September rain"],["Oct",["150.3",150.3],12,"October rain"],["Nov",["232.7",232.7],17,"November rain"],["Dec",["197.1",197.1],17,"December rain"]]],"(millimeters)","Average rainfall by month"]]}
    """.trimIndent()

    @Test fun searchWidgetParsesTwelveMonthsWithRainAndNoPopularity() {
        val table = SearchClimateParser.parse(searchHydrated, currentMonth = 11)
        assertNotNull(table)
        assertEquals(ClimateSource.SEARCH, table!!.source)
        assertEquals(12, table.rows.size)
        // Row order starts with the current month (November), then wraps.
        assertEquals(listOf(11, 12, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10), table.rows.map { it.month })
        val nov = table.rows.first()
        assertEquals("Nov", nov.monthLabel)
        assertEquals(10.0, nov.highC, 0.001)
        assertEquals(3.0, nov.lowC, 0.001)
        assertEquals(232.7, nov.rainMm!!, 0.001)
        assertEquals(17, nov.rainyDays)
        assertEquals(WeatherIconKind.RAIN, nov.icon)
        val jan = table.rows.first { it.month == 1 }
        assertEquals(7.0, jan.highC, 0.001)
        assertEquals(0.0, jan.lowC, 0.001)
        assertTrue(table.rows.all { it.popularity == null })
    }

    @Test fun searchWidgetParsesEscapedHydrationString() {
        val escaped = searchHydrated.replace("\\", "\\\\").replace("\"", "\\\"")
        val table = SearchClimateParser.parse(escaped, currentMonth = 1)
        assertNotNull(table)
        assertEquals(12, table!!.rows.size)
        assertEquals(7.0, table.rows.first { it.month == 1 }.highC, 0.001)
    }

    @Test fun searchWidgetRejectsMissingOrShortData() {
        assertNull(SearchClimateParser.parse("", 1))
        assertNull(SearchClimateParser.parse("{\"x\":1}", 1))
        assertNull(SearchClimateParser.parse(searchHydrated.replace("\"Dec\"", "\"Dex\""), 1))
    }

    @Test fun openMeteoAveragesDailyRowsByMonth() {
        val body = openMeteoBody()
        val table = OpenMeteoClimateParser.parse(body, currentMonth = 6)
        assertNotNull(table)
        assertEquals(ClimateSource.OPEN_METEO, table!!.source)
        assertEquals(6, table.rows.first().month)
        val jan = table.rows.first { it.month == 1 }
        // Two January samples: highs 5 and 7, lows 0 and 2.
        assertEquals(6.0, jan.highC, 0.001)
        assertEquals(1.0, jan.lowC, 0.001)
        assertEquals(30.0, jan.rainMm!!, 0.001)
        assertEquals(1, jan.rainyDays)
        assertTrue(table.rows.all { it.popularity == null })
    }

    @Test fun openMeteoRejectsIncompleteYear() {
        val body = openMeteoBody(months = (1..11).toList())
        assertNull(OpenMeteoClimateParser.parse(body, 1))
        assertNull(OpenMeteoClimateParser.parse("{}", 1))
        assertNull(OpenMeteoClimateParser.parse("", 1))
    }

    @Test fun openMeteoIconFallsBackToWeatherCodeWithoutRain() {
        val body = openMeteoBody(withPrecip = false, code = 71)
        val table = OpenMeteoClimateParser.parse(body, 1)!!
        assertTrue(table.rows.all { it.icon == WeatherIconKind.SNOW })
        assertTrue(table.rows.all { it.rainyDays == null })
    }

    @Test fun policySearchWinsAndNeverMixes() {
        val search = SearchClimateParser.parse(searchHydrated, 1)
        val meteo = OpenMeteoClimateParser.parse(openMeteoBody(), 1)
        assertEquals(ClimateSource.SEARCH, ClimatePolicy.choose(search, meteo)!!.source)
        assertEquals(ClimateSource.OPEN_METEO, ClimatePolicy.choose(null, meteo)!!.source)
        val short = search!!.copy(rows = search.rows.take(11))
        assertEquals(ClimateSource.OPEN_METEO, ClimatePolicy.choose(short, meteo)!!.source)
        assertNull(ClimatePolicy.choose(short, null))
    }

    @Test fun iconRulesUseRainyDaysAndTemperature() {
        assertEquals(WeatherIconKind.SNOW, ClimateIcons.fromRainAndTemp(0.0, -3.0, 20.0, 5))
        assertEquals(WeatherIconKind.RAIN, ClimateIcons.fromRainAndTemp(10.0, 3.0, 232.7, 17))
        assertEquals(WeatherIconKind.SUNNY, ClimateIcons.fromRainAndTemp(25.0, 12.0, 40.0, 3))
        assertEquals(WeatherIconKind.PARTLY_CLOUDY, ClimateIcons.fromRainAndTemp(18.0, 8.0, 90.0, 4))
        assertEquals(WeatherIconKind.CLOUDY, ClimateIcons.fromRainAndTemp(11.0, 6.0, 20.0, 7))
        // No rainy days: weather code decides.
        assertEquals(WeatherIconKind.SUNNY, ClimateIcons.fromWeatherCode(0, 20.0, 10.0, null, null))
        assertEquals(WeatherIconKind.RAIN, ClimateIcons.fromWeatherCode(61, 12.0, 5.0, null, null))
        assertEquals(WeatherIconKind.SNOW, ClimateIcons.fromWeatherCode(73, 0.0, -4.0, null, null))
    }

    private fun openMeteoBody(
        months: List<Int> = (1..12).toList(),
        withPrecip: Boolean = true,
        code: Int = 3,
    ): String {
        val times = mutableListOf<String>()
        val maxs = mutableListOf<String>()
        val mins = mutableListOf<String>()
        val precips = mutableListOf<String>()
        val codes = mutableListOf<String>()
        for (month in months) {
            // Two samples per month so the mean is checked, not a single value.
            val highBase = month + 5.0
            times += "\"2023-%02d-15\"".format(month); maxs += (highBase - 1).toString(); mins += (month - 1).toString(); precips += "10.0"; codes += code.toString()
            times += "\"2024-%02d-15\"".format(month); maxs += (highBase + 1).toString(); mins += (month + 1).toString(); precips += if (month == 1) "50.0" else "10.0"; codes += code.toString()
        }
        val precipPart = if (withPrecip) ",\"precipitation_sum\":[${precips.joinToString(",")}]" else ""
        return """{"daily":{"time":[${times.joinToString(",")}],"temperature_2m_max":[${maxs.joinToString(",")}],"temperature_2m_min":[${mins.joinToString(",")}]$precipPart,"weather_code":[${codes.joinToString(",")}]}}"""
    }
}
