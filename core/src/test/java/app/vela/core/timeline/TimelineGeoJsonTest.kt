package app.vela.core.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** A day as GeoJSON (Davis fixture). */
class TimelineGeoJsonTest {
    private val min = 60_000L
    private fun pt(minute: Int, lat: Double, lng: Double) = TimelinePoint(minute * min, lat, lng, 10.0)

    // A stay in Davis, a drive across town, a stay there.
    private val day = buildList {
        for (m in 0..20 step 2) add(pt(m, 38.5600 + (m % 3) * 0.00005, -121.7600))
        for (k in 1..9) add(pt(20 + k, 38.5600 - k * 0.0045, -121.7600 + k * 0.0050))
        for (m in 30..60 step 5) add(pt(m, 38.5195, -121.7150 + (m % 2) * 0.00004))
    }

    @Test fun `geojson carries the track, visits and trips in lng-lat order`() {
        val built = TimelineDbSync.build(LocalDate.of(1970, 1, 1), day)
        assertEquals(2, built.visits.size)
        assertEquals(1, built.trips.size)
        val named = built.visits.mapIndexed { i, v -> if (i == 0) v.copy(labelOverride = "Home \"sweet\"") else v }
        val json = TimelineGeoJson.of(day, named, built.trips, "Vela 1970-01-01")
        assertTrue(json.startsWith("{\"type\":\"FeatureCollection\",\"features\":["))
        assertTrue(json.endsWith("]}"))
        assertTrue(json.contains("\"kind\":\"track\",\"name\":\"Vela 1970-01-01\""))
        // GeoJSON coordinates are lng first, not lat first.
        assertTrue(json.contains("[-121.760000,38.560000]"))
        assertTrue(json.contains("\"kind\":\"visit\",\"name\":\"Home \\\"sweet\\\"\""))
        assertTrue(json.contains("\"kind\":\"visit\",\"name\":null"))
        assertTrue(json.contains("\"kind\":\"trip\",\"mode\":\"driving\""))
        assertTrue(json.contains("\"distance_m\":"))
    }

    @Test fun `geojson with no fixes is an empty but valid collection`() {
        assertEquals(
            "{\"type\":\"FeatureCollection\",\"features\":[]}",
            TimelineGeoJson.of(emptyList(), emptyList(), emptyList(), "Empty"),
        )
    }
}
