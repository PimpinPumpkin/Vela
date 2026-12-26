package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

class NwsAlertsParserTest {

    private val nowMs = OffsetDateTime.parse("2026-10-23T15:35:00-06:00").toInstant().toEpochMilli()

    @Test fun parsesPolygonAndZoneOnlyAndDropsCancelAndExpired() {
        val json = """
        {
          "type": "FeatureCollection",
          "features": [
            {
              "id": "urn:oid:2.49.0.1.840.0.171e316e.001.1",
              "type": "Feature",
              "properties": {
                "id": "urn:oid:2.49.0.1.840.0.171e316e.001.1",
                "status": "Actual",
                "messageType": "Alert",
                "event": "Severe Thunderstorm Warning",
                "severity": "Severe",
                "urgency": "Immediate",
                "certainty": "Observed",
                "headline": "Severe Thunderstorm Warning issued October 23 at 3:29PM MDT",
                "description": "Severe thunderstorm moving east.\nLarge hail possible.",
                "instruction": null,
                "areaDesc": "Dona Ana, NM; Luna, NM",
                "effective": "2026-10-23T15:29:00-06:00",
                "expires": "2026-10-23T16:00:00-06:00",
                "senderName": "NWS El Paso Tx/Santa Teresa NM",
                "geocode": { "UGC": ["NMC013", "NMC029"] },
                "affectedZones": ["https://api.weather.gov/zones/county/NMC013"]
              },
              "geometry": {
                "type": "Polygon",
                "coordinates": [[[-106.80, 32.30], [-106.70, 32.30], [-106.70, 32.40], [-106.80, 32.30]]]
              }
            },
            {
              "id": "urn:oid:zone-only",
              "type": "Feature",
              "properties": {
                "status": "Actual",
                "messageType": "Update",
                "event": "High Wind Warning",
                "severity": "Extreme",
                "headline": "High Wind Warning until 8:00PM",
                "description": "Damaging winds.",
                "instruction": "Secure loose objects.",
                "areaDesc": "Central Wyoming",
                "effective": "2026-10-23T14:00:00-06:00",
                "expires": "2026-10-23T20:00:00-06:00",
                "senderName": "NWS Riverton WY",
                "geocode": { "UGC": ["WYZ018"] },
                "affectedZones": ["https://api.weather.gov/zones/forecast/WYZ018", "https://api.weather.gov/zones/forecast/WYZ019"]
              },
              "geometry": null
            },
            {
              "id": "urn:oid:cancelled",
              "type": "Feature",
              "properties": {
                "status": "Actual",
                "messageType": "Cancel",
                "event": "Tornado Warning",
                "severity": "Extreme",
                "expires": "2026-10-23T18:00:00-06:00"
              },
              "geometry": null
            },
            {
              "id": "urn:oid:expired",
              "type": "Feature",
              "properties": {
                "status": "Actual",
                "messageType": "Alert",
                "event": "Flash Flood Warning",
                "severity": "Severe",
                "expires": "2026-10-23T15:00:00-06:00"
              },
              "geometry": null
            }
          ]
        }
        """.trimIndent()

        val hazards = NwsAlertsParser.parseAlerts(json, nowMs)
        assertEquals(2, hazards.size)

        val storm = hazards[0]
        assertEquals("urn:oid:2.49.0.1.840.0.171e316e.001.1", storm.id)
        assertEquals(HazardKind.THUNDERSTORM, storm.kind)
        assertEquals(HazardSeverity.SEVERE, storm.severity)
        assertNull(storm.instruction)
        assertEquals(1, storm.polygons.size)
        assertEquals(4, storm.polygons[0][0].size)
        assertNotNull(storm.point)
        assertEquals(listOf("https://api.weather.gov/zones/county/NMC013", "NMC029"), storm.zoneIds)
        assertEquals("NWS El Paso Tx/Santa Teresa NM", storm.issuer)

        val wind = hazards[1]
        assertEquals("urn:oid:zone-only", wind.id)
        assertEquals(HazardKind.WIND, wind.kind)
        assertEquals(HazardSeverity.EXTREME, wind.severity)
        assertTrue(wind.polygons.isEmpty())
        assertNull(wind.point)
        assertEquals(
            listOf("https://api.weather.gov/zones/forecast/WYZ018", "https://api.weather.gov/zones/forecast/WYZ019"),
            wind.zoneIds,
        )
        assertEquals("Secure loose objects.", wind.instruction)
    }

    @Test fun parsesMultiPolygonZoneGeometry() {
        val zoneJson = """
        {
          "type": "Feature",
          "geometry": {
            "type": "MultiPolygon",
            "coordinates": [
              [[[-121.80, 38.50], [-121.70, 38.50], [-121.70, 38.60], [-121.80, 38.50]]],
              [[[-121.60, 38.40], [-121.50, 38.40], [-121.50, 38.50], [-121.60, 38.40]]]
            ]
          }
        }
        """.trimIndent()
        val polys = NwsAlertsParser.parseZoneGeometry(zoneJson)
        assertEquals(2, polys.size)
        assertEquals(38.50, polys[0][0][0].lat, 1e-4)
        assertEquals(-121.80, polys[0][0][0].lng, 1e-4)
    }
}
