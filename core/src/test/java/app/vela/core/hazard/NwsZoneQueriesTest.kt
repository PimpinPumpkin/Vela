package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class NwsZoneQueriesTest {
    private fun where(q: NwsZoneQueries.Query) =
        URLDecoder.decode(q.query.substringAfter("where=").substringBefore("&"), "UTF-8")

    @Test fun landFireMarineAndCountyZonesGoToTheirOwnLayers() {
        val plan = NwsZoneQueries.plan(
            listOf(
                "https://api.weather.gov/zones/forecast/CAZ006",
                "https://api.weather.gov/zones/forecast/CAZ006", // twice: one entry
                "TXZ083",
                "https://api.weather.gov/zones/fire/CAZ211",
                "https://api.weather.gov/zones/forecast/ANZ150",
                "https://api.weather.gov/zones/county/WAC045",
                "not-a-zone",
            ),
        )
        val layers = plan.map { it.layer }
        assertEquals(listOf(8, 9, 5, 6, 10, 2), layers)
        assertEquals("state_zone IN ('CA006','TX083')", where(plan[0]))
        assertEquals("state_zone IN ('CA211')", where(plan[1]))
        assertEquals("id IN ('ANZ150')", where(plan[2]))
        assertEquals("(state='WA' AND fips LIKE '%045')", where(plan[5]))
    }

    @Test fun returnedRowsMapBackToTheAlertsZoneKeys() {
        val plan = NwsZoneQueries.plan(listOf("CAZ006", "ANZ150", "WAC045", "CAZ211"))
        val byLayer = plan.associateBy { it.layer }
        assertEquals("forecast/CAZ006", byLayer[8]!!.keyOf(mapOf("state_zone" to "CA006")))
        assertEquals("forecast/ANZ150", byLayer[5]!!.keyOf(mapOf("id" to "ANZ150")))
        assertEquals("county/WAC045", byLayer[2]!!.keyOf(mapOf("state" to "WA", "fips" to "53045")))
        assertNull(byLayer[8]!!.keyOf(mapOf("state_zone" to "bad")))
        // The key is the one the feed's cache uses for the same alert zone URL.
        assertEquals("forecast/CAZ006", HazardPolicy.zoneKey("https://api.weather.gov/zones/forecast/CAZ006"))
    }

    @Test fun batchesAreCapped() {
        val zones = (1..170).map { "TXZ" + it.toString().padStart(3, '0') }
        val plan = NwsZoneQueries.plan(zones)
        assertEquals(3, plan.size)
        assertTrue(plan.all { it.layer == 8 })
    }

    @Test fun zoneQueriesAskForDegrees() {
        val plan = NwsZoneQueries.plan(listOf("CAZ006"))
        assertEquals(1, plan.size)
        assertTrue(plan.single().query.contains("outSR=4326"))
    }

    @Test fun mapServiceReplyParses() {
        val text = """{"type":"FeatureCollection","features":[
          {"type":"Feature","properties":{"state_zone":"CA006"},"geometry":{"type":"Polygon","coordinates":[[[-122.0,38.5],[-121.5,38.5],[-121.5,38.9],[-122.0,38.9],[-122.0,38.5]]]}},
          {"type":"Feature","properties":{"state_zone":"CA038"},"geometry":null}]}"""
        val rows = NwsAlertsParser.parseZoneBatch(text)
        assertEquals(2, rows.size)
        assertEquals("CA006", rows[0].first["state_zone"])
        assertEquals(1, rows[0].second.size)
        assertTrue(rows[1].second.isEmpty())
    }

    @Test fun kindsOfTheNewProducts() {
        assertEquals(HazardKind.WINTER, NwsAlertsParser.kindForEvent("Winter Storm Warning"))
        assertEquals(HazardKind.WINTER, NwsAlertsParser.kindForEvent("Wind Chill Warning"))
        assertEquals(HazardKind.WINTER, NwsAlertsParser.kindForEvent("Extreme Cold Warning"))
        assertEquals(HazardKind.WIND, NwsAlertsParser.kindForEvent("Storm Warning"))
        assertEquals(HazardKind.WIND, NwsAlertsParser.kindForEvent("High Wind Warning"))
        assertEquals(HazardKind.MARINE, NwsAlertsParser.kindForEvent("Hazardous Seas Warning"))
        assertEquals(HazardKind.FIRE, NwsAlertsParser.kindForEvent("Red Flag Warning"))
        assertEquals(HazardKind.CYCLONE, NwsAlertsParser.kindForEvent("Tropical Storm Warning"))
    }

    @Test fun anErrorReplyIsAFailureNotAnEmptyAnswer() {
        val err = """{"error":{"code":400,"message":"Failed to execute query.","details":[]}}"""
        val failed = runCatching { NwsAlertsParser.parseZoneBatch(err) }.isFailure
        assertTrue(failed)
        // A null property never becomes the text "null".
        val rows = NwsAlertsParser.parseZoneBatch("""{"features":[{"properties":{"state":"WA","fips":null},"geometry":null}]}""")
        assertEquals(setOf("state"), rows[0].first.keys)
    }

    @Test fun countiesAreBatchedSmallerAndSurgeIsAFlood() {
        val counties = (1..90).map { "WAC" + it.toString().padStart(3, '0') }
        assertEquals(3, NwsZoneQueries.plan(counties).size)
        assertEquals(HazardKind.FLOOD, NwsAlertsParser.kindForEvent("Storm Surge Warning"))
    }
}
