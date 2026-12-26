package app.vela.core.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChipStaleTest {
    @Test
    fun anotherTownIsStaleANeighborhoodIsNot() {
        assertFalse(WeatherPolicy.chipStale(0.0))
        assertFalse(WeatherPolicy.chipStale(WeatherPolicy.MOVE_M - 1))
        assertTrue(WeatherPolicy.chipStale(WeatherPolicy.MOVE_M))
        assertTrue(WeatherPolicy.chipStale(Double.MAX_VALUE))
    }

    @Test
    fun theFallbackIsOpenMeteosOwnPick() {
        assertEquals("best_match", WeatherPolicy.FALLBACK_MODEL)
        // The regional box that took in Alaska, Hawaii and Puerto Rico still picks the US blend there;
        // MapWeather falls back to the best match when the blend has no data.
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(64.84, -147.72))
    }
}
