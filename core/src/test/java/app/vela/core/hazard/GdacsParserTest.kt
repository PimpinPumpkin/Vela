package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GdacsParserTest {

    @Test fun parsesEventsAndRepairsMojibake() {
        val json = """
        {
          "type": "FeatureCollection",
          "features": [
            {
              "type": "Feature",
              "properties": {
                "eventtype": "TC",
                "eventid": 1001341,
                "episodeid": 7,
                "name": "Tropical Cyclone VANCE-26",
                "htmldescription": "<b>Red Tropical Cyclone VANCE-26 in MÃ©xico from: 21 Oct 2026 to: 23 Oct 2026 .</b>",
                "alertlevel": "Red",
                "fromdate": "2026-10-21T15:00:00",
                "todate": "2026-10-23T15:00:00",
                "country": "MÃ©xico",
                "severitydata": {
                  "severity": 296.29,
                  "severitytext": "Hurricane/Typhoon > 74 mph (maximum wind speed of 296 km/h)",
                  "severityunit": "km/h"
                },
                "url": {
                  "geometry": "https://www.gdacs.org/gdacsapi/api/polygons/getgeometry?eventtype=TC&eventid=1001341&episodeid=7",
                  "report": "https://www.gdacs.org/report.aspx?eventid=1001341&episodeid=7&eventtype=TC"
                }
              },
              "geometry": { "type": "Point", "coordinates": [-105.5, 19.2] }
            },
            {
              "type": "Feature",
              "properties": {
                "eventtype": "EQ",
                "eventid": 2002,
                "episodeid": 1,
                "name": "Earthquake",
                "htmldescription": "Orange Earthquake",
                "alertlevel": "Orange",
                "fromdate": "2026-10-22T08:00:00",
                "todate": "2026-10-22T08:00:00",
                "country": "Chile",
                "severitydata": {
                  "severity": 7.0,
                  "severitytext": "Magnitude 7M, Depth:18km",
                  "severityunit": "M"
                }
              },
              "geometry": { "type": "Point", "coordinates": [-71.5, -33.0] }
            }
          ]
        }
        """.trimIndent()

        val list = GdacsParser.parseEvents(json)
        assertEquals(2, list.size)

        val tc = list[0]
        assertEquals(HazardKind.CYCLONE, tc.kind)
        assertEquals(HazardSeverity.EXTREME, tc.severity)
        assertEquals("México", tc.areaDesc)
        assertTrue(tc.description.contains("México"))
        assertTrue(!tc.description.contains("<b>"))
        assertNotNull(tc.point)
        assertEquals(19.2, tc.point!!.lat, 1e-4)
        assertEquals("Tropical Cyclone VANCE-26", tc.title)
        assertEquals(listOf("https://www.gdacs.org/gdacsapi/api/polygons/getgeometry?eventtype=TC&eventid=1001341&episodeid=7"), tc.zoneIds)
        assertEquals("GDACS_TC_1001341_7", tc.id)

        val eq = list[1]
        assertEquals(HazardKind.EARTHQUAKE, eq.kind)
        assertEquals(HazardSeverity.SEVERE, eq.severity)
        assertEquals("Magnitude 7M, Depth:18km", eq.magnitudeText)
    }

    @Test fun geometryPicksPolyConesAndSkipsPolyGlobalAndEarthquakes() {
        val geomJson = """
        {
          "type": "FeatureCollection",
          "features": [
            {
              "type": "Feature",
              "properties": { "class": "Poly_Global" },
              "geometry": {
                "type": "Polygon",
                "coordinates": [[[-122.0, 38.0], [-121.0, 38.0], [-121.0, 39.0], [-122.0, 38.0]]]
              }
            },
            {
              "type": "Feature",
              "properties": { "class": "Poly_Cones" },
              "geometry": {
                "type": "Polygon",
                "coordinates": [[[-105.0, 19.0], [-104.0, 19.0], [-104.0, 20.0], [-105.0, 19.0]]]
              }
            }
          ]
        }
        """.trimIndent()

        val tcPolys = GdacsParser.parseGeometry(geomJson, "TC")
        assertEquals(1, tcPolys.size)
        assertEquals(19.0, tcPolys[0][0][0].lat, 1e-4)

        val eqPolys = GdacsParser.parseGeometry(geomJson, "EQ")
        assertTrue(eqPolys.isEmpty())

        // A reply with only points (track, centroid) gives no polygon: the event keeps its Point.
        val pointsOnly = """
        {"type":"FeatureCollection","features":[
          {"type":"Feature","properties":{"Class":"Point_Centroid"},"geometry":{"type":"Point","coordinates":[-105.0,19.0]}}
        ]}
        """.trimIndent()
        assertTrue(GdacsParser.parseGeometry(pointsOnly, "TC").isEmpty())
    }

    @Test fun dropsEndedEventsAndForeignGeometryUrls() {
        val json = """
        {"type":"FeatureCollection","features":[
          {"type":"Feature","properties":{"eventtype":"FL","eventid":5,"episodeid":1,"name":"Flood","alertlevel":"Orange","iscurrent":"false"},
           "geometry":{"type":"Point","coordinates":[10.0,10.0]}},
          {"type":"Feature","properties":{"eventtype":"VO","eventid":6,"episodeid":2,"name":"Volcano","alertlevel":"Red","iscurrent":"true",
             "url":{"geometry":"https://example.com/getgeometry?eventtype=VO"}},
           "geometry":{"type":"Point","coordinates":[11.0,11.0]}}
        ]}
        """.trimIndent()
        val list = GdacsParser.parseEvents(json)
        assertEquals(1, list.size)
        assertEquals(HazardKind.VOLCANO, list[0].kind)
        assertTrue(list[0].zoneIds.isEmpty())
    }
}
