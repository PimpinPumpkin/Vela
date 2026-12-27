package app.vela.core.area

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** Month icons from real monthly data (Abbotsford, BC, the brief's reference city): Google's own
 *  table shows rain November to May and October, sun June to September. */
class AreaClimateIconTest {
    private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    // Google Search "weather by month" values for Abbotsford ().
    private val high = listOf(7, 9, 11, 15, 18, 21, 24, 25, 21, 15, 10, 6)
    private val low = listOf(0, 1, 3, 5, 8, 10, 12, 12, 10, 6, 3, 0)
    private val rainMm = listOf(201.6, 134.1, 147.3, 113.1, 92.4, 67.4, 41.4, 44.7, 79.6, 150.3, 232.7, 197.1)
    private val rainDays = listOf(16, 13, 15, 12, 10, 8, 4, 4, 8, 12, 17, 17)
    private val snowDays = listOf(3, 2, 1, 0, 0, 0, 0, 0, 0, 0, 1, 3)

    private fun googleBlocks(snow: List<Int> = snowDays, highs: List<Int> = high, lows: List<Int> = low): String {
        val temp = months.indices.joinToString(",") { i ->
            val mean = (highs[i] + lows[i]) / 2
            "[\"${months[i]}\",[\"$mean°\",$mean],[\"${lows[i]}°\",${lows[i]}],[\"${highs[i]}°\",${highs[i]}],\"x\"]"
        }
        val rain = months.indices.joinToString(",") { i ->
            "[\"${months[i]}\",[\"${rainMm[i]}\",${rainMm[i]}],${rainDays[i]},\"x\"]"
        }
        val snowRows = months.indices.joinToString(",") { i -> "[\"${months[i]}\",[\"1\",1],${snow[i]},\"x\"]" }
        return "{\"a\":[[\"Temperatures\",10,[\"x\"],[$temp]]],\"b\":[[\"Rainfall\",10,[\"Days\"],[$rain]]]," +
            "\"c\":[[\"Snowfall\",10,[\"Days\"],[$snowRows]]]}"
    }

    @Test fun googleTableGivesRainInWinterAndSunInSummer() {
        val table = SearchClimateParser.parse(googleBlocks(), currentMonth = 11)
        assertNotNull(table)
        val byMonth = table!!.rows.associateBy { it.month }
        for (m in listOf(6, 7, 8, 9)) assertEquals("month $m", WeatherIconKind.SUNNY, byMonth.getValue(m).icon)
        for (m in listOf(10, 11, 12, 1, 2, 3, 4, 5)) assertEquals("month $m", WeatherIconKind.RAIN, byMonth.getValue(m).icon)
        assertEquals(10.0, byMonth.getValue(11).highC, 0.001)
        assertEquals(3.0, byMonth.getValue(11).lowC, 0.001)
    }

    @Test fun usSessionPageGivesCelsiusEqualToTheReference() {
        // The three month tables as a US-region session receives them (Fahrenheit set first),
        // and trimmed to the arrays.
        val page = checkNotNull(javaClass.getResource("/area/climate-abbotsford-us-session.txt")).readText()
        val table = SearchClimateParser.parse(page, currentMonth = 11)!!
        assertEquals(ClimateSource.SEARCH, table.source)
        val want = mapOf(11 to (10 to 3), 12 to (6 to 0), 1 to (7 to 0), 2 to (9 to 1), 3 to (11 to 3), 4 to (15 to 5),
            5 to (18 to 8), 6 to (21 to 10), 7 to (24 to 12), 8 to (25 to 12), 9 to (21 to 10), 10 to (15 to 6))
        for (row in table.rows) {
            val (h, l) = want.getValue(row.month)
            assertEquals("high ${row.month}", h.toDouble(), row.highC, 0.001)
            assertEquals("low ${row.month}", l.toDouble(), row.lowC, 0.001)
        }
        assertEquals(listOf(11, 12, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10), table.rows.map { it.month })
        val icons = table.rows.associate { it.month to it.icon }
        for (m in 6..9) assertEquals(WeatherIconKind.SUNNY, icons[m])
        for (m in listOf(10, 11, 12, 1, 2, 3, 4, 5)) assertEquals(WeatherIconKind.RAIN, icons[m])
        assertEquals(232.7, table.rows.first().rainMm!!, 0.05)
    }

    @Test fun snowyMonthsShowSnow() {
        // A cold inland month: more snowy than rainy days.
        val snow = snowDays.toMutableList().also { it[0] = 18 }
        val highs = high.toMutableList().also { it[0] = -5 }
        val lows = low.toMutableList().also { it[0] = -14 }
        val table = SearchClimateParser.parse(googleBlocks(snow, highs, lows), currentMonth = 1)!!
        assertEquals(WeatherIconKind.SNOW, table.rows.first { it.month == 1 }.icon)
    }

    @Test fun kindsCoverPartCloudAndCloudFromRainyDays() {
        assertEquals(WeatherIconKind.PARTLY_CLOUDY, ClimateIcons.fromRainAndTemp(15.0, 5.0, 30.0, 4))
        assertEquals(WeatherIconKind.CLOUDY, ClimateIcons.fromRainAndTemp(15.0, 5.0, 60.0, 8))
        assertEquals(WeatherIconKind.SUNNY, ClimateIcons.fromRainAndTemp(21.0, 10.0, 67.4, 8))
        assertEquals(WeatherIconKind.RAIN, ClimateIcons.fromRainAndTemp(18.0, 8.0, 92.4, 10))
    }

    @Test fun openMeteoCountsRainyDaysFromTwoMillimeters() {
        // One wet day (12 mm) and one drizzle day (1.5 mm) per sample month: one rainy day.
        val times = ArrayList<String>(); val maxs = ArrayList<String>(); val mins = ArrayList<String>(); val pr = ArrayList<String>()
        for (m in 1..12) {
            times += "\"2024-%02d-10\"".format(m); maxs += "20.0"; mins += "8.0"; pr += "12.0"
            times += "\"2024-%02d-11\"".format(m); maxs += "20.0"; mins += "8.0"; pr += "1.5"
        }
        val body = "{\"daily\":{\"time\":[${times.joinToString(",")}],\"temperature_2m_max\":[${maxs.joinToString(",")}]," +
            "\"temperature_2m_min\":[${mins.joinToString(",")}],\"precipitation_sum\":[${pr.joinToString(",")}]}}"
        val table = OpenMeteoClimateParser.parse(body, 1)!!
        assertEquals(1, table.rows.first().rainyDays)
        assertEquals(WeatherIconKind.SUNNY, table.rows.first().icon)
    }
}
