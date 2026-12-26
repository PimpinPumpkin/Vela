package app.vela.core.incident

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A closure whose line crosses the view is kept even when its first point is outside. */
class IncidentLineCrossingTest {
    private val davis = IncidentBox(38.3, -122.0, 38.9, -121.2)
    private val london = IncidentBox(51.4, -0.3, 51.6, 0.0)

    @Test fun open511LineCrossingBoxIsKeptWithMidPin() {
        val body = """{"events":[{"id":"x/1","status":"ACTIVE","event_type":"CONSTRUCTION","description":"Road closed.",
          "roads":[{"name":"I-80"}],"geography":{"type":"LineString","coordinates":[[-122.5,38.55],[-120.8,38.55]]}}]}"""
        val r = IncidentParsers.open511(body, "drivebc.ca", davis)
        assertEquals(1, r.size)
        assertEquals(38.55, r[0].lat, 1e-9)
        assertEquals(-121.65, r[0].lng, 1e-9)
        assertEquals(2, r[0].line.size)
    }

    @Test fun open511LineEntirelyOutsideIsDropped() {
        val body = """{"events":[{"id":"x/2","status":"ACTIVE","event_type":"CONSTRUCTION","description":"Road closed.",
          "roads":[{"name":"I-80"}],"geography":{"type":"LineString","coordinates":[[-120.5,38.55],[-120.0,38.55]]}}]}"""
        assertTrue(IncidentParsers.open511(body, "drivebc.ca", davis).isEmpty())
    }

    @Test fun tflLineCrossingBoxIsKeptWithMidPin() {
        val body = """[{"id":"T10","status":"Active","category":"Works","comments":"Works.","location":"[A40] Westway",
          "geography":{"type":"LineString","coordinates":[[-0.5,51.52],[0.2,51.52]]}}]"""
        val r = IncidentParsers.tfl(body, london)
        assertEquals(1, r.size)
        assertEquals(51.52, r[0].lat, 1e-9)
        assertEquals(-0.15, r[0].lng, 1e-9)
        assertEquals(2, r[0].line.size)
    }

    @Test fun tflPinInsideBoxKeepsFirstPoint() {
        val body = """[{"id":"T11","status":"Active","category":"Works","comments":"Works.","location":"[A40] Westway",
          "geography":{"type":"LineString","coordinates":[[-0.17,51.52],[0.5,51.52]]}}]"""
        val r = IncidentParsers.tfl(body, london)
        assertEquals(1, r.size)
        assertEquals(51.52, r[0].lat, 1e-9)
        assertEquals(-0.17, r[0].lng, 1e-9)
    }

    @Test fun nswLineCrossingBoxIsKeptWithMidPin() {
        val body = """{"features":[{"id":"1","geometry":{"type":"LineString","coordinates":[[-122.5,38.55],[-120.8,38.55]]},
          "properties":{"mainCategory":"CRASH","periods":[],"roads":[{"mainStreet":"I-80","suburb":"Sacramento"}],"headline":"Crash"}}]}"""
        val r = IncidentParsers.nsw(body, davis)
        assertEquals(1, r.size)
        assertEquals(38.55, r[0].lat, 1e-9)
        assertEquals(-121.65, r[0].lng, 1e-9)
    }

    @Test fun antimeridianLineCrossingBoxIsKept() {
        val box = IncidentBox(38.3, 179.5, 38.9, -179.5)
        val body = """{"events":[{"id":"x/9","status":"ACTIVE","event_type":"CONSTRUCTION","description":"Road closed.",
          "roads":[{"name":"I-80"}],"geography":{"type":"LineString","coordinates":[[178.0,38.55],[178.5,38.55],[-178.0,38.55]]}}]}"""
        val r = IncidentParsers.open511(body, "drivebc.ca", box)
        assertEquals(1, r.size)
        assertEquals(38.55, r[0].lat, 1e-9)
        assertEquals(178.5, r[0].lng, 1e-9)
    }
}
