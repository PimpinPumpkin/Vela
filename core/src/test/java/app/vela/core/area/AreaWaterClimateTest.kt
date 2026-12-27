package app.vela.core.area

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AreaWaterClimateTest {
    // Trimmed from the real Open-Meteo Marine reply for Malaga (the 15th of each month, 2024-2025).
    private val malaga = """{"latitude":36.708336,"longitude":-4.3749847,"daily":{"time":["2024-01-15","2024-02-15","2024-03-15","2024-04-15","2024-05-15","2024-06-15","2024-07-15","2024-08-15","2024-09-15","2024-10-15","2024-11-15","2024-12-15","2025-01-15","2025-02-15","2025-03-15","2025-04-15","2025-05-15","2025-06-15","2025-07-15","2025-08-15","2025-09-15","2025-10-15","2025-11-15","2025-12-15"],"sea_surface_temperature_mean":[13.8,15.4,15.3,17.4,17.7,20.6,22.9,26.4,23.5,19.3,20.2,18.2,15.8,15.5,15.5,17.2,17.7,23.3,23.2,27.8,22.9,21.6,17.5,16.5]}}"""

    @Test fun averagesEachMonthOverTheYears() {
        val m = WaterClimate.parse(malaga, 36.72, -4.42)!!
        assertEquals(12, m.size)
        assertEquals((13.8 + 15.8) / 2, m.getValue(1), 0.001)
        assertEquals((26.4 + 27.8) / 2, m.getValue(8), 0.001)
    }

    @Test fun inlandAllNullGivesNoColumn() {
        val nulls = """{"latitude":49.04,"longitude":-122.29,"daily":{"time":["2024-01-15","2024-02-15"],"sea_surface_temperature_mean":[null,null]}}"""
        assertNull(WaterClimate.parse(nulls, 49.05, -122.3))
    }

    @Test fun cellFurtherThan20kmIsDropped() {
        // Same reply read for a place about 55 km north of the cell.
        assertNull(WaterClimate.parse(malaga, 37.2, -4.37))
    }

    @Test fun missingMonthOrBadJsonGivesNull() {
        assertNull(WaterClimate.parse("not json", 36.72, -4.42))
        val partial = malaga.replace("2024-02-15", "2024-01-16").replace("2025-02-15", "2025-01-16")
        assertNull(WaterClimate.parse(partial, 36.72, -4.42))
    }

    @Test fun urlSpansThreeFullYears() {
        val u = WaterClimate.url(36.7234, -4.4199, 2026)
        assertTrue(u.contains("latitude=36.72&longitude=-4.42"))
        assertTrue(u.contains("start_date=2023-01-01&end_date=2025-12-31"))
        assertEquals("2023-2025", WaterClimate.years(2026))
    }

    @Test fun applyToFillsRowsAndCaption() {
        val rows = (1..12).map { MonthlyClimate(it, "M$it", 20.0, 10.0) }
        val out = WaterClimate.applyTo(ClimateTable(rows, ClimateSource.SEARCH), mapOf(1 to 15.0), 2026)
        assertEquals(15.0, out.rows[0].waterC!!, 0.0)
        assertNull(out.rows[1].waterC)
        assertEquals(WaterClimate.years(2026), out.waterCaption)
        assertNull(WaterClimate.applyTo(ClimateTable(rows, ClimateSource.SEARCH), null, 2026).waterCaption)
    }
}
