package app.vela.core.weather

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Trimmed from `marine_raw/marine-santacruz.json` (current + daily + cell only). */
private const val SANTA_CRUZ_JSON = """{
  "latitude": 36.958336, "longitude": -122.04166,
  "current": {"sea_surface_temperature": 18.9, "wave_height": 2.18, "wave_period": 9.2,
    "wave_direction": 259, "swell_wave_height": 2.04, "swell_wave_period": 7.6},
  "daily": {"time": ["2026-11-30"],
    "sea_surface_temperature_max": [19.0, 18.8, 18.8],
    "sea_surface_temperature_min": [18.8, 18.7, 18.7]}
}"""

/** Trimmed from `marine_raw/marine-tahoe.json`: a lake answers HTTP 200 with nulls. */
private const val TAHOE_JSON = """{
  "latitude": 39.208336, "longitude": -120.04166,
  "current": {"sea_surface_temperature": null, "wave_height": null, "wave_period": null,
    "wave_direction": null, "swell_wave_height": null, "swell_wave_period": null},
  "daily": {"time": ["2026-11-30"],
    "sea_surface_temperature_max": [null, null, null],
    "sea_surface_temperature_min": [null, null, null]}
}"""

private fun beachPlace(category: String?, name: String = "Santa Cruz Main Beach") =
    Place(id = "p1", name = name, location = LatLng(36.96, -122.03), category = category)

class SeaConditionsParserTest {

    @Test fun santaCruzParses() {
        val s = SeaConditionsParser.parse(SANTA_CRUZ_JSON)!!
        assertEquals(18.9, s.waterC!!, 0.0)
        assertEquals(2.18, s.waveM!!, 0.0)
        assertEquals(9.2, s.wavePeriodS!!, 0.0)
        assertEquals(2.04, s.swellM!!, 0.0)
        assertEquals(7.6, s.swellPeriodS!!, 0.0)
        assertEquals(19.0, s.waterMaxC!!, 0.0)
        assertEquals(18.8, s.waterMinC!!, 0.0)
        assertEquals(36.958336, s.cellLat, 0.0)
        assertEquals(-122.04166, s.cellLng, 0.0)
        assertTrue(s.hasReading)
    }

    @Test fun lakeReplyIsNoReadingNeverZero() {
        val s = SeaConditionsParser.parse(TAHOE_JSON)!!
        assertNull(s.waterC)
        assertNull(s.waterMinC)
        assertNull(s.waterMaxC)
        assertNull(s.waveM)
        assertFalse(s.hasReading)
    }

    @Test fun malformedReplyIsNull() {
        assertNull(SeaConditionsParser.parse(""))
        assertNull(SeaConditionsParser.parse("{}"))
        assertNull(SeaConditionsParser.parse("""{"latitude": 1.0}"""))
    }
}

class SeaPolicyTest {

    // The category table: swim/surf spots in, businesses and names out.

    @Test fun beachesAndSwimSpotsApply() {
        for (c in listOf("Beach", "Bay beach", "Nudist beach", "Surf spot", "Surfing spot", "Swimming area", "Swim area", "Bathing beach")) {
            assertTrue(c, SeaPolicy.appliesTo(c))
            assertTrue(c, SeaPolicy.appliesTo(beachPlace(c)))
        }
    }

    @Test fun businessesAndNamesDoNotApply() {
        // The category decides, never the name: a restaurant NAMED "Beach House" is out.
        assertFalse(SeaPolicy.appliesTo(beachPlace("Restaurant", "Beach House")))
        assertFalse(SeaPolicy.appliesTo(beachPlace("Beach resort", "Beach resort")))
        for (c in listOf(null, "", "Hotel", "Bar", "Cafe", "Surf school", "Surf shop", "Tourist attraction", "Swimming pool")) {
            assertFalse(c.toString(), SeaPolicy.appliesTo(c))
            if (c != null) assertFalse(c, SeaPolicy.appliesTo(beachPlace(c)))
        }
    }

    @Test fun nearCellKeptFarCellDropped() {
        // A beach at its own sea cell (a kilometer off) is kept.
        assertTrue(SeaPolicy.cellNear(36.96, -122.03, 36.958336, -122.04166))
        // Davis CA (the unit-test town) against a Santa Cruz sea cell: ~130 km, dropped.
        assertFalse(SeaPolicy.cellNear(38.5449, -121.7405, 36.958336, -122.04166))
    }

    @Test fun cacheKeyRoundsTo005AndFreshForAnHour() {
        assertEquals("36.95,-122.05", SeaPolicy.cacheKey(36.96, -122.03))
        assertEquals(SeaPolicy.cacheKey(36.96, -122.03), SeaPolicy.cacheKey(36.97, -122.04))
        val now = 5_000_000L
        assertTrue(SeaPolicy.cacheFresh(now, now - 59 * 60 * 1000L))
        assertFalse(SeaPolicy.cacheFresh(now, now - SeaPolicy.TTL_MS))
        assertFalse(SeaPolicy.cacheFresh(now, 0L))
    }

    @Test fun marineUrlPinsShape() {
        val url = SeaPolicy.marineUrl(36.958336, -122.04166)
        assertTrue(url, url.startsWith("https://marine-api.open-meteo.com/v1/marine?"))
        assertTrue(url, url.contains("latitude=36.96&longitude=-122.04"))
        assertTrue(url, url.contains("current=sea_surface_temperature,wave_height"))
        assertTrue(url, url.contains("daily=sea_surface_temperature_max,sea_surface_temperature_min"))
        assertTrue(url, url.contains("timezone=auto"))
    }

    @Test fun labelsFollowReaderUnits() {
        assertEquals("17°", SeaPolicy.waterLabel(17.3, false))
        assertEquals("62°", SeaPolicy.waterLabel(16.7, true))
        assertEquals("0.6 m", SeaPolicy.waveLabel(0.6, false))
        assertEquals("2.0 ft", SeaPolicy.waveLabel(0.6, true))
    }

    @Test fun offshoreKmRounds() {
        assertEquals(1, SeaPolicy.offshoreKm(36.96, -122.03, 36.958336, -122.04166))
    }
}
