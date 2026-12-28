package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Test

class EonetParserTest {

    @Test fun keepsNewestPositionPerEventAndDropsClosed() {
        val json = """
        {
          "type": "FeatureCollection",
          "features": [
            {
              "type": "Feature",
              "properties": {
                "id": "EONET_25590",
                "title": "Wildfire BEE HAVEN (2) (24-06), Hamilton, Florida",
                "description": "28 Miles NW from LAKE CITY, FL",
                "link": "https://eonet.gsfc.nasa.gov/api/v3/events/EONET_25590/geojson",
                "closed": null,
                "date": "2026-10-21T10:00:00Z",
                "magnitudeValue": 1200.0,
                "magnitudeUnit": "acres",
                "categories": [{"id": "wildfires", "title": "Wildfires"}],
                "sources": [{"id": "IRWIN", "url": "https://irwin.doi.gov/observer/incidents/2026-FLFLS-260601105"}]
              },
              "geometry": {"type": "Point", "coordinates": [-82.80, 30.40]}
            },
            {
              "type": "Feature",
              "properties": {
                "id": "EONET_25590",
                "title": "Wildfire BEE HAVEN (2) (24-06), Hamilton, Florida",
                "description": "28 Miles NW from LAKE CITY, FL",
                "link": "https://eonet.gsfc.nasa.gov/api/v3/events/EONET_25590/geojson",
                "closed": null,
                "date": "2026-10-22T21:45:00Z",
                "magnitudeValue": 2060.0,
                "magnitudeUnit": "acres",
                "categories": [{"id": "wildfires", "title": "Wildfires"}],
                "sources": [{"id": "IRWIN", "url": "https://irwin.doi.gov/observer/incidents/2026-FLFLS-260601105"}]
              },
              "geometry": {"type": "Point", "coordinates": [-82.8577778, 30.4952778]}
            },
            {
              "type": "Feature",
              "properties": {
                "id": "EONET_99999",
                "title": "Closed Wildfire",
                "closed": "2026-10-22T00:00:00Z",
                "date": "2026-10-21T00:00:00Z",
                "categories": [{"id": "wildfires", "title": "Wildfires"}]
              },
              "geometry": {"type": "Point", "coordinates": [-121.7, 38.5]}
            }
          ]
        }
        """.trimIndent()

        val events = EonetParser.parseEvents(json)
        assertEquals(1, events.size)
        val e = events[0]
        assertEquals("EONET_25590", e.id)
        assertEquals(HazardKind.FIRE, e.kind)
        assertEquals(HazardSeverity.MODERATE, e.severity)
        assertEquals("2060 acres", e.magnitudeText)
        assertEquals(30.4952778, e.point!!.lat, 1e-6)
        assertEquals(-82.8577778, e.point!!.lng, 1e-6)
    }
}
