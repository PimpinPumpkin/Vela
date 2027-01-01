package app.vela.core.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarineSourcesTest {

    @Test fun `CoopsSource selects nearest station and parses latest water temperature`() {
        val stationsJson = """
            {"stations":[{"id":"9414290","name":"San Francisco","lat":37.8063,"lng":-122.4659}]}
        """.trimIndent()
        val step1 = CoopsSource.parse(listOf(stationsJson), 37.80, -122.47, 1_000L)
        assertNotNull(step1.nextUrl)
        assertTrue(step1.nextUrl!!.contains("station=9414290"))

        val dataJson = """
            {"metadata":{"id":"9414290","name":"San Francisco","lat":"37.8063","lon":"-122.4659"},"data":[{"t":"2026-12-29 08:30","v":"13.4"}]}
        """.trimIndent()
        val step2 = CoopsSource.parse(listOf(stationsJson, dataJson), 37.80, -122.47, 1_000L)
        assertNotNull(step2.reading)
        assertEquals(13.4, step2.reading!!.waterC, 0.01)
        assertEquals("NOAA CO-OPS", step2.reading!!.source)
    }

    @Test fun `GeoMetMarineSource parses Canadian marine water temperature`() {
        val geoJson = """
            {"features":[{"geometry":{"coordinates":[-123.12,49.28]},"properties":{"station_name":"Point Atkinson","sea_surface_temperature":8.7,"observation_datetime":"2026-12-29T08:00:00Z"}}]}
        """.trimIndent()
        val step = GeoMetMarineSource.parse(listOf(geoJson), 49.28, -123.12, 1_000L)
        assertNotNull(step.reading)
        assertEquals(8.7, step.reading!!.waterC, 0.01)
        assertEquals("Point Atkinson", step.reading!!.detail)
    }

    @Test fun `CoastWatchErddapSource parses global satellite SST csv`() {
        val csv = """
            time,latitude,longitude,sea_surface_temperature
            UTC,degrees_north,degrees_east,degree_C
            2026-12-29T00:00:00Z,25.200,55.250,24.6
        """.trimIndent()
        val step = CoastWatchErddapSource.parse(listOf(csv), 25.20, 55.25, 1_000L)
        assertNotNull(step.reading)
        assertEquals(24.6, step.reading!!.waterC, 0.01)
        assertEquals("NOAA CoastWatch SST", step.reading!!.source)
    }

    @Test fun `CoastWatchErddapSource covers North American coastal waters`() {
        assertTrue(CoastWatchErddapSource.covers(37.8, -122.4))
        assertTrue(CoastWatchErddapSource.covers(25.8, -80.1))
    }
}
