package app.vela.core.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherPolicyTest {


    @Test fun canadaRoutesToCma() {
        assertEquals("cma_grapes_global", WeatherPolicy.modelForLocation(44.65, -63.57))
        assertEquals("cma_grapes_global", WeatherPolicy.modelForLocation(43.65, -79.38))
        assertEquals("cma_grapes_global", WeatherPolicy.modelForLocation(49.28, -123.12))
    }

    @Test fun usRoutesToNbm() {
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(39.74, -104.99))
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(40.71, -74.0))
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(34.05, -118.24))
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(25.76, -80.19))
    }

    @Test fun europeRoutesToMetno() {
        assertEquals("metno_seamless", WeatherPolicy.modelForLocation(51.5, -0.12))
        assertEquals("metno_seamless", WeatherPolicy.modelForLocation(48.85, 2.35))
        assertEquals("metno_seamless", WeatherPolicy.modelForLocation(52.52, 13.4))
        assertEquals("metno_seamless", WeatherPolicy.modelForLocation(59.91, 10.75))
    }

    @Test fun asiaRoutesToGfs() {
        assertEquals("gfs_seamless", WeatherPolicy.modelForLocation(35.68, 139.69))
        assertEquals("gfs_seamless", WeatherPolicy.modelForLocation(1.35, 103.82))
        assertEquals("gfs_seamless", WeatherPolicy.modelForLocation(22.28, 114.15))
    }

    @Test fun oceaniaRoutesToGem() {
        assertEquals("gem_seamless", WeatherPolicy.modelForLocation(-33.87, 151.21))
        assertEquals("gem_seamless", WeatherPolicy.modelForLocation(-36.85, 174.76))
    }

    @Test fun borderCitiesRouteByCountry() {
        // Seattle, Chicago,
        // Detroit, Buffalo, and Bellingham are US ground; Vancouver, Toronto,
        // Montreal, Winnipeg, and Windsor are Canadian; Paris is EU.
        assertEquals("cma_grapes_global", WeatherPolicy.modelForLocation(49.28, -123.12))
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(47.60, -122.33))
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(48.75, -122.48))
        assertEquals("cma_grapes_global", WeatherPolicy.modelForLocation(49.90, -97.14))
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(41.88, -87.63))
        assertEquals("cma_grapes_global", WeatherPolicy.modelForLocation(43.65, -79.38))
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(42.89, -78.88))
        assertEquals("cma_grapes_global", WeatherPolicy.modelForLocation(45.50, -73.57))
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(42.33, -83.05))
        assertEquals("cma_grapes_global", WeatherPolicy.modelForLocation(42.31, -83.04))
        assertEquals("metno_seamless", WeatherPolicy.modelForLocation(48.86, 2.35))
    }

    @Test fun alaskaPanhandleStaysUS() {
        // 58,-134 sits inside both boxes but is US ground
        // (Juneau); northern BC at the same latitude is Canadian.
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(58.0, -134.0))
        assertEquals("cma_grapes_global", WeatherPolicy.modelForLocation(58.0, -120.0))
    }

    @Test fun borderEpsilon() {
        // A hundredth of a degree across the 49th parallel and the 45N line flips.
        assertEquals("cma_grapes_global", WeatherPolicy.modelForLocation(49.01, -120.0))
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(48.99, -120.0))
        assertEquals("cma_grapes_global", WeatherPolicy.modelForLocation(45.01, -73.0))
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(44.99, -73.0))
    }

    @Test fun boxEdgesAreInclusive() {
        assertEquals("best_match", WeatherPolicy.modelForLocation(41.0, -52.0))
        assertEquals("ncep_nbm_conus", WeatherPolicy.modelForLocation(24.0, -66.0))
        assertEquals("metno_seamless", WeatherPolicy.modelForLocation(35.0, 45.0))
        assertEquals("gfs_seamless", WeatherPolicy.modelForLocation(-11.0, 60.0))
        assertEquals("gem_seamless", WeatherPolicy.modelForLocation(-50.0, 110.0))
    }

    @Test fun outsideAllBoxesFallsBack() {
        assertEquals("best_match", WeatherPolicy.modelForLocation(0.0, 0.0))
        assertEquals("best_match", WeatherPolicy.modelForLocation(-15.0, -30.0))
        assertEquals("best_match", WeatherPolicy.modelForLocation(20.0, 20.0))
    }


    @Test fun coverBuckets() {
        assertEquals(Sky.CLEAR, SkyPolicy.skyFor(0, 0))
        assertEquals(Sky.CLEAR, SkyPolicy.skyFor(0, 4))
        assertEquals(Sky.CLEAR, SkyPolicy.skyFor(1, 5))
        assertEquals(Sky.CLEAR, SkyPolicy.skyFor(1, 29))
        assertEquals(Sky.PARTLY, SkyPolicy.skyFor(2, 30))
        assertEquals(Sky.PARTLY, SkyPolicy.skyFor(2, 54))
        assertEquals(Sky.CLOUDY, SkyPolicy.skyFor(3, 55))
        assertEquals(Sky.CLOUDY, SkyPolicy.skyFor(3, 74))
        assertEquals(Sky.CLOUDY, SkyPolicy.skyFor(3, 75))
        assertEquals(Sky.CLOUDY, SkyPolicy.skyFor(3, 100))
    }

    @Test fun coverOverridesCodeBucket() {
        // Code says clear but cover says overcast: cover wins.
        assertEquals(Sky.CLOUDY, SkyPolicy.skyFor(0, 90))
        assertEquals(Sky.PARTLY, SkyPolicy.skyFor(0, 40))
    }

    @Test fun codesWithoutCover() {
        assertEquals(Sky.CLEAR, SkyPolicy.skyFor(0, null))
        assertEquals(Sky.CLEAR, SkyPolicy.skyFor(1, null))
        assertEquals(Sky.PARTLY, SkyPolicy.skyFor(2, null))
        assertEquals(Sky.CLOUDY, SkyPolicy.skyFor(3, null))
    }

    @Test fun fogCodes() {
        assertEquals(Sky.FOG, SkyPolicy.skyFor(45, null))
        assertEquals(Sky.FOG, SkyPolicy.skyFor(48, null))
        assertEquals(Sky.FOG, SkyPolicy.skyFor(45, 90))
    }

    @Test fun drizzleCodes() {
        for (code in listOf(51, 53, 55, 57)) {
            assertEquals(Sky.DRIZZLE, SkyPolicy.skyFor(code, null))
            assertEquals(Sky.DRIZZLE, SkyPolicy.skyFor(code, 90))
        }
    }

    @Test fun rainCodes() {
        for (code in listOf(61, 63, 65, 66, 67, 80, 81, 82)) {
            assertEquals(Sky.RAIN, SkyPolicy.skyFor(code, null))
            assertEquals(Sky.RAIN, SkyPolicy.skyFor(code, 10))
        }
    }

    @Test fun snowCodes() {
        for (code in listOf(71, 73, 75, 77, 85, 86)) {
            assertEquals(Sky.SNOW, SkyPolicy.skyFor(code, null))
            assertEquals(Sky.SNOW, SkyPolicy.skyFor(code, 10))
        }
    }

    @Test fun thunderCodes() {
        for (code in listOf(95, 96, 99)) {
            assertEquals(Sky.THUNDER, SkyPolicy.skyFor(code, null))
            assertEquals(Sky.THUNDER, SkyPolicy.skyFor(code, 10))
        }
    }

    @Test fun unknownCodeIsCloudy() {
        assertEquals(Sky.CLOUDY, SkyPolicy.skyFor(999, null))
        assertEquals(Sky.CLOUDY, SkyPolicy.skyFor(-1, null))
    }


    @Test fun firstFetchAlwaysGoes() {
        assertTrue(WeatherPolicy.shouldRefresh(1_000L, 0L, Double.MAX_VALUE, 0L))
    }

    @Test fun freshAndNearSkips() {
        val now = 1_000_000L
        assertFalse(WeatherPolicy.shouldRefresh(now, now - 60_000L, 100.0, 0L))
    }

    @Test fun staleRefetches() {
        val now = 5_000_000L
        assertTrue(WeatherPolicy.shouldRefresh(now, now - WeatherPolicy.TTL_MS, 0.0, 0L))
        assertFalse(WeatherPolicy.shouldRefresh(now, now - WeatherPolicy.TTL_MS + 1, 0.0, 0L))
    }

    @Test fun farMoveRefetches() {
        val now = 2_000_000L
        assertTrue(WeatherPolicy.shouldRefresh(now, now - 60_000L, WeatherPolicy.MOVE_M, 0L))
        assertFalse(WeatherPolicy.shouldRefresh(now, now - 60_000L, WeatherPolicy.MOVE_M - 1, 0L))
    }

    @Test fun backoffGateBlocks() {
        val now = 3_000_000L
        assertFalse(WeatherPolicy.shouldRefresh(now, now - WeatherPolicy.TTL_MS - 1, 99_999.0, now + 1))
        assertTrue(WeatherPolicy.shouldRefresh(now + 1, now - WeatherPolicy.TTL_MS - 1, 99_999.0, now + 1))
    }

    @Test fun parisAsksItsOwnModelAndRoundsBothWays() {
        assertEquals("metno_seamless", WeatherPolicy.modelForLocation(48.86, 2.35))
        assertEquals(62, WeatherPolicy.displayTemp(16.7, true))
        assertEquals(17, WeatherPolicy.displayTemp(16.7, false))
    }

    @Test fun precipLabelHandlesRainSnowDryNullAndImperial() {
        assertEquals(null, WeatherPolicy.precipLabel(null, null, false))
        assertEquals(
            WeatherPolicy.PrecipLabel(WeatherPolicy.PrecipKind.DRY, ""),
            WeatherPolicy.precipLabel(0.0, 0.0, false),
        )
        assertEquals(
            WeatherPolicy.PrecipLabel(WeatherPolicy.PrecipKind.RAIN, "0.4 mm"),
            WeatherPolicy.precipLabel(0.4, 0.0, false),
        )
        assertEquals(
            WeatherPolicy.PrecipLabel(WeatherPolicy.PrecipKind.SNOW, "1.2 cm"),
            WeatherPolicy.precipLabel(2.5, 1.2, false),
        )
        assertEquals(
            WeatherPolicy.PrecipLabel(WeatherPolicy.PrecipKind.RAIN, "0.50 in"),
            WeatherPolicy.precipLabel(12.7, 0.0, true),
        )
        assertEquals(
            WeatherPolicy.PrecipLabel(WeatherPolicy.PrecipKind.SNOW, "1.0 in"),
            WeatherPolicy.precipLabel(0.0, 2.54, true),
        )
    }

    @Test fun temperaturesRoundToTheNearestDegree() {
        assertEquals(34, WeatherPolicy.displayTemp(1.2, true))
        assertEquals(63, WeatherPolicy.displayTemp(17.3, true))
        assertEquals(62, WeatherPolicy.displayTemp(16.7, true))
    }

    @Test fun backoffDoublesToCap() {
        assertEquals(0L, WeatherPolicy.backoffDelayMs(0))
        assertEquals(30_000L, WeatherPolicy.backoffDelayMs(1))
        assertEquals(60_000L, WeatherPolicy.backoffDelayMs(2))
        assertEquals(120_000L, WeatherPolicy.backoffDelayMs(3))
        assertEquals(600_000L, WeatherPolicy.backoffDelayMs(99))
    }

    @Test fun aServerCanBeMovedOrSwitchedOff() {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=38.54"
        assertEquals(url, WeatherPolicy.moved(url, emptyMap()))
        assertEquals("https://wx.example.org/v1/forecast?latitude=38.54", WeatherPolicy.moved(url, mapOf("api.open-meteo.com" to "https://wx.example.org/")))
        assertEquals(null, WeatherPolicy.moved(url, mapOf("api.open-meteo.com" to "")))
    }
}
