package app.vela.data

import app.vela.core.weather.SeaConditions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private fun reading(cellLat: Double = 36.958336, cellLng: Double = -122.04166, waterC: Double? = 18.9) =
    SeaConditions(waterC, 18.8, 19.0, 2.18, 9.2, 2.04, 7.6, cellLat, cellLng)

private const val SANTA_CRUZ_LAT = 36.96
private const val SANTA_CRUZ_LNG = -122.03

/** Davis, California: the unit-test town, ~130 km from the Santa Cruz sea cell. */
private const val DAVIS_LAT = 38.5449
private const val DAVIS_LNG = -121.7405

/** REVIEW-A1-1: a cached reading is served only when fresh, read, and near this beach. */
class SeaLoaderFixTest {

    @Test fun freshNearReadingIsServed() {
        val at = 5_000_000L
        val e = SeaLoader.Entry(at, reading())
        assertEquals(18.9, SeaLoader.valid(e, SANTA_CRUZ_LAT, SANTA_CRUZ_LNG, at + 1000L)!!.waterC!!, 0.0)
    }

    @Test fun farBeachDoesNotGetAnotherBeachsReading() {
        // The poisoning sequence: a reading cached for Santa Cruz must read as
        // no reading in Davis, even though both lookups share the cache entry.
        val at = 5_000_000L
        val e = SeaLoader.Entry(at, reading())
        assertNull(SeaLoader.valid(e, DAVIS_LAT, DAVIS_LNG, at + 1000L))
    }

    @Test fun staleNullAndUnreadEntriesAreNoReading() {
        val now = 5_000_000L
        assertNull(SeaLoader.valid(SeaLoader.Entry(now - 61 * 60 * 1000L, reading()), SANTA_CRUZ_LAT, SANTA_CRUZ_LNG, now))
        assertNull(SeaLoader.valid(SeaLoader.Entry(now, null), SANTA_CRUZ_LAT, SANTA_CRUZ_LNG, now))
        assertNull(SeaLoader.valid(SeaLoader.Entry(now, reading(waterC = null)), SANTA_CRUZ_LAT, SANTA_CRUZ_LNG, now))
    }
}
