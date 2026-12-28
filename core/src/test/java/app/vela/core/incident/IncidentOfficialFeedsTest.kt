package app.vela.core.incident

import app.vela.core.model.distanceTo
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The German motorway, Flemish and Hong Kong readers, on made-up reports. */
class IncidentOfficialFeedsTest {
    private val now = java.time.Instant.parse("2026-12-20T12:00:00Z").toEpochMilli()

    private fun entry(id: String, type: String, subtitle: String, words: String = "", future: Boolean = false) =
        """{"identifier":"$id","display_type":"$type","future":$future,"subtitle":"$subtitle","startTimestamp":"2026-12-18T08:00:00+01:00",
           "description":["$words"],"coordinate":{"lat":50.05,"long":8.45},
           "geometry":{"type":"LineString","coordinates":[[8.44,50.05],[8.45,50.05],[8.46,50.05]]}}"""

    @Test fun motorwayEntriesKeepTheRoadDirectionAndDate() {
        val body = """{"warning":[${entry("a", "WARNING", " Aroad -> Btown", "- Unfall")},${entry("b", "WARNING", "x", "2 Fahrstreifen gesperrt")}]}"""
        val got = IncidentParsers.autobahn(body, "A3", "autobahn.de", null, now)
        assertEquals(listOf(IncidentKind.ACCIDENT, IncidentKind.LANE_CLOSURE), got.map { it.kind })
        assertEquals("A3 Aroad \u2192 Btown", got[0].title)
        assertEquals("A3", got[1].title)
        assertEquals("Since Dec 18, 2026", got[0].detail)
        assertEquals(8.45, got[0].lng, 1e-9)
    }

    @Test fun motorwayClosuresAndRoadworksAndNothingFromTheFuture() {
        val closure = """{"closure":[${entry("c", "CLOSURE_ENTRY_EXIT", "AS Somewhere (Richtung Elsewhere)")},${entry("d", "CLOSURE", "", future = true)}]}"""
        val got = IncidentParsers.autobahn(closure, "A61", "autobahn.de", null, now)
        assertEquals(1, got.size)
        assertEquals(IncidentKind.CLOSURE, got[0].kind)
        assertEquals("A61 entrance or exit", got[0].title)
        val works = """{"roadworks":[${entry("e", "ROADWORKS", "Aroad -> Btown")}]}"""
        assertEquals(IncidentKind.CONSTRUCTION, IncidentParsers.autobahn(works, "A61", "autobahn.de", null, now).single().kind)
        assertTrue(IncidentParsers.autobahn("not json", "A61", "autobahn.de", null, now).isEmpty())
    }

    @Test fun onlyTheMotorwaysInTheViewAreAsked() {
        val table = Autobahn.parseCells("# made up\nA3\t500,84 500,85\nA5\t500,86\nA9\t520,120\nbad\t1,1\n")
        assertEquals(setOf("A3", "A5", "A9"), table.keys)
        assertEquals(listOf("A3", "A5"), Autobahn.roadsFor(IncidentBox(50.01, 8.41, 50.09, 8.69), table))
        assertTrue(Autobahn.roadsFor(IncidentBox(38.5, -121.8, 38.6, -121.7), table).isEmpty())
    }

    @Test fun theShippedMotorwayTableCoversGermany() {
        assertTrue(Autobahn.cells.size > 60)
        val frankfurt = Autobahn.roadsFor(IncidentBox(50.0, 8.5, 50.2, 8.8))
        assertTrue(frankfurt.toString(), "A3" in frankfurt && "A5" in frankfurt)
        assertTrue(Autobahn.urls("https://example.org/o/autobahn", IncidentBox(50.0, 8.5, 50.2, 8.8)).first().endsWith("/services/warning"))
    }

    @Test fun belgianMetersBecomeDegrees() {
        // Values from the EPSG definition of 31370, computed with PROJ.
        assertTrue(Lambert72.toWgs84(70907.64, 211059.73).distanceTo(LatLng(51.204086, 3.237051)) < 2.0)
        assertTrue(Lambert72.toWgs84(155913.5, 175385.2).distanceTo(LatLng(50.888791, 4.452796)) < 2.0)
    }

    @Test fun flemishDatexCoordinatesAreConverted() {
        val body = """<ns2:situationRecord xsi:type="ns2:MaintenanceWorks" id="r1"><ns2:validity><validityStatus>active</validityStatus>
            <validityTimeSpecification><overallStartTime>2026-12-01T08:00:00+01:00</overallStartTime></validityTimeSpecification></ns2:validity>
            <ns3:gmlLineString srsName="EPSG:31370"><ns3:posList>70907.64 211059.73 70900.13 211049.0</ns3:posList></ns3:gmlLineString></ns2:situationRecord>
            <ns2:situationRecord xsi:type="ns2:MaintenanceWorks" id="r2"><ns3:pointCoordinates><ns3:latitude>175385.2</ns3:latitude>
            <ns3:longitude>155913.5</ns3:longitude></ns3:pointCoordinates></ns2:situationRecord>"""
        val got = IncidentParsers.datex(body, "verkeerscentrum.be", null, now)
        assertEquals(2, got.size)
        assertEquals(51.204, got[0].lat, 0.001)
        assertEquals("Since Dec 1, 2026", got[0].detail)
        assertEquals(50.889, got[1].lat, 0.001)
        assertEquals(4.453, got[1].lng, 0.001)
    }

    @Test fun hongKongReportsWithAPositionOnly() {
        fun message(id: String, heading: String, content: String, at: String = "<LATITUDE>22.30</LATITUDE><LONGITUDE>114.17</LONGITUDE>", status: String = "NEW") =
            """<message><INCIDENT_HEADING_EN>$heading</INCIDENT_HEADING_EN><LOCATION_EN>Made Up Road</LOCATION_EN>
               <ANNOUNCEMENT_DATE>2026-12-20T11:13:00</ANNOUNCEMENT_DATE><INCIDENT_STATUS_EN>$status</INCIDENT_STATUS_EN>
               <ID>$id</ID><CONTENT_EN>$content</CONTENT_EN>$at</message>"""
        val body = "<list>" + message("1", "Traffic Accident", "One lane is closed &amp; traffic is busy.") +
            message("2", "Road Works", "All lanes are closed.") +
            message("3", "Traffic Accident", "Cleared.", status = "CLOSED") +
            message("4", "Burst Pipe", "The road is re-opened to all traffic.") +
            message("5", "Traffic Accident", "No position.", at = "<LATITUDE/><LONGITUDE/>") + "</list>"
        val got = IncidentParsers.hongKong(body, "td.gov.hk", null)
        assertEquals(listOf("td.gov.hk:1", "td.gov.hk:2"), got.map { it.id })
        assertEquals(IncidentKind.ACCIDENT, got[0].kind)
        assertEquals(IncidentKind.CLOSURE, got[1].kind)
        assertEquals("Made Up Road", got[0].title)
        assertEquals("One lane is closed & traffic is busy.\nAnnounced Dec 20, 11:13 AM, Hong Kong time", got[0].detail)
    }
}
