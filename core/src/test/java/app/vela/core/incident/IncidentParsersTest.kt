package app.vela.core.incident

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.data.OpenServiceDials
import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IncidentParsersTest {
    private val now = java.time.Instant.parse("2026-11-29T12:00:00Z").toEpochMilli()
    private val davis = IncidentBox(38.3, -122.0, 38.9, -121.2)

    @Test fun wzdxMapsLaneImpactAndDropsExpiredAndFarAway() {
        val body = """{"features":[
          {"id":"a","geometry":{"type":"LineString","coordinates":[[-121.75,38.55],[-121.74,38.56],[-121.73,38.57]]},
           "properties":{"core_details":{"event_type":"work-zone","road_names":["I-80"],"direction":"eastbound","description":"Paving"},
           "start_date":"2026-11-28T08:00:00Z","end_date":"2026-12-02T08:00:00Z","vehicle_impact":"some-lanes-closed"}},
          {"id":"b","geometry":{"type":"Point","coordinates":[-121.7,38.5]},
           "properties":{"core_details":{"event_type":"work-zone","road_names":["CA-99"]},"vehicle_impact":"all-lanes-closed"}},
          {"id":"old","geometry":{"type":"Point","coordinates":[-121.7,38.5]},
           "properties":{"core_details":{"event_type":"work-zone"},"end_date":"2026-11-01T00:00:00Z"}},
          {"id":"far","geometry":{"type":"Point","coordinates":[-100.0,40.0]},"properties":{"core_details":{"event_type":"work-zone"}}}
        ]}"""
        val r = IncidentParsers.wzdx(body, "wzdx-test", davis, now)
        assertEquals(listOf("a", "b"), r.map { it.id })
        assertEquals(IncidentKind.LANE_CLOSURE, r[0].kind)
        assertEquals("I-80 eastbound", r[0].title)
        assertEquals(IncidentKind.CLOSURE, r[1].kind)
    }

    @Test fun open511ReadsClosureWordingAndLine() {
        val body = """{"events":[{"id":"x/1","status":"ACTIVE","event_type":"CONSTRUCTION","description":"Bridge closed. Detour in effect.",
          "roads":[{"name":"Hwy 1"}],"geography":{"type":"LineString","coordinates":[[-121.8,38.6],[-121.7,38.6]]}},
          {"id":"x/2","status":"ARCHIVED","event_type":"INCIDENT","description":"x","geography":{"type":"Point","coordinates":[-121.8,38.6]}}]}"""
        val r = IncidentParsers.open511(body, "drivebc.ca", davis)
        assertEquals(1, r.size)
        assertEquals(IncidentKind.CLOSURE, r[0].kind)
        assertEquals("Hwy 1", r[0].title)
        assertEquals(2, r[0].line.size)
    }

    @Test fun castleRockLayerDecidesTheKind() {
        val body = """{"item2":[{"itemId":"77","location":[38.55,-121.74],"title":""},{"itemId":"78","location":[10.0,10.0]}]}"""
        val r = IncidentParsers.castleRock("ConstructionClosures", body, "511test.example", davis)
        assertEquals(1, r.size)
        assertEquals(IncidentKind.CLOSURE, r[0].kind)
        assertEquals("https://511test.example/tooltip/ConstructionClosures/77?lang=en&noCss=true", r[0].textUrl)
        assertEquals(IncidentKind.CONSTRUCTION, IncidentParsers.castleRock("CurrentRoadwork", body, "h", davis)[0].kind)
        assertEquals(IncidentKind.HAZARD, IncidentParsers.castleRock("Incidents", body, "h", davis)[0].kind)
    }

    @Test fun nzAndTflAndDigitrafficParse() {
        val nz = """{"response":{"roadevent":[{"id":5,"eventType":"Road Work","eventDescription":"Road Closed","impact":"Closed","journey":{"name":"SH1"},"geometry":"MULTILINESTRING ((168.33 -46.59, 168.34 -46.60))","eventComments":"c"}]}}"""
        assertEquals(IncidentKind.CLOSURE, IncidentParsers.nzta(nz, null)[0].kind)
        val tfl = """[{"id":"T1","status":"Active","category":"Collisions","comments":"c","location":"[A40] X","geography":{"type":"Point","coordinates":[-0.17,51.52]}},
            {"id":"T2","status":"Recurring","category":"Works","geography":{"type":"Point","coordinates":[-0.17,51.52]}}]"""
        val t = IncidentParsers.tfl(tfl, null)
        assertEquals(1, t.size); assertEquals(IncidentKind.ACCIDENT, t[0].kind); assertEquals("A40 X", t[0].title)
        val fi = """{"features":[{"geometry":{"type":"Point","coordinates":[22.7,60.7]},"properties":{"situationId":"G1","announcements":[
            {"title":"Tie 2250, Poytya. Liikennetiedote. ","locationDetails":{"roadAddressLocation":{"primaryPoint":{"roadAddress":{"road":2250}}}},"features":[{"name":"Tie on suljettu liikenteelta"}],"timeAndDuration":{"endTime":"2026-12-30T22:00:00Z"}}]}}]}"""
        val f = IncidentParsers.digitraffic(fi, null, now)
        assertEquals(IncidentKind.CLOSURE, f[0].kind); assertEquals("Road 2250", f[0].title)
    }

    @Test fun onRouteKeepsOnlyIncidentsNearTheLineWorstFirst() {
        val route = listOf(LatLng(38.55, -121.80), LatLng(38.55, -121.70))
        val near = RoadIncident("n", IncidentKind.CONSTRUCTION, 38.5502, -121.75, "", source = "s")
        val closed = RoadIncident("c", IncidentKind.CLOSURE, 38.5501, -121.72, "Elm", source = "s")
        val parallel = RoadIncident("p", IncidentKind.CLOSURE, 38.5540, -121.75, "", source = "s")
        val r = IncidentMath.onRoute(listOf(near, parallel, closed), route)
        assertEquals(listOf("c", "n"), r.map { it.id })
        assertEquals("Road closed: Elm", IncidentMath.rowText(closed))
        assertEquals("Construction", IncidentMath.rowText(near))
    }

    @Test fun dedupeDropsTheSameKindWithinTwoBlocks() {
        val a = RoadIncident("a", IncidentKind.CLOSURE, 38.5500, -121.7500, "", source = "one")
        val b = RoadIncident("b", IncidentKind.CLOSURE, 38.5503, -121.7502, "", source = "two")
        val c = RoadIncident("c", IncidentKind.CONSTRUCTION, 38.5500, -121.7500, "", source = "two")
        assertEquals(listOf("a", "c"), IncidentMath.dedupe(listOf(a, b, c)).map { it.id })
    }

    @Test fun dedupeJoinsACrashTwoFeedsNameDifferently() {
        val a = RoadIncident("a", IncidentKind.CLOSURE, 38.5500, -121.7500, "", source = "one")
        val b = RoadIncident("b", IncidentKind.ACCIDENT, 38.5503, -121.7502, "", source = "two")
        val c = RoadIncident("c", IncidentKind.HAZARD, 38.5504, -121.7502, "", source = "one")
        // The other feed's crash is the closure's cause; one feed's own closure and hazard are two reports.
        assertEquals(listOf("a", "c"), IncidentMath.dedupe(listOf(a, b, c)).map { it.id })
        assertEquals(listOf("b"), IncidentMath.dedupe(listOf(b, c)).map { it.id })
        // One feed listing a crash and a hazard at one spot means both.
        assertEquals(listOf("b", "d"), IncidentMath.dedupe(listOf(b, c.copy(id = "d", source = "two"))).map { it.id })
    }

    @Test fun aMovedOrStoppedFeedAddressFollowsTheRemoteSettings() {
        val feed = IncidentFeeds.all.first { it.id == "tfl.gov.uk" }
        val view = IncidentBox(51.4, -0.2, 51.6, 0.0)
        try {
            OpenServiceDials.source = { Calibration.DEFAULT.copy(openDataUrls = mapOf("https://api.tfl.gov.uk" to "https://moved.example.org/v2")) }
            assertEquals(listOf("https://moved.example.org/v2/Road/all/Disruption"), feed.urlsFor(view))
            OpenServiceDials.source = { Calibration.DEFAULT.copy(openDataUrls = mapOf("https://api.tfl.gov.uk" to "")) }
            assertTrue(feed.urlsFor(view).isEmpty())
        } finally {
            OpenServiceDials.source = { CalibrationStore.latest }
        }
        assertEquals(listOf("https://api.tfl.gov.uk/Road/all/Disruption"), feed.urlsFor(view))
    }

    @Test fun cityAlertSkipsNewsAndPoliceRows() {
        val body = """{"incidents":[
          {"id":"1","source":"mo511","category":"infra","type":"Construction","title":"I-70 lane closed","lat":38.55,"lon":-121.74},
          {"id":"2","source":"davis-media","category":"infra","type":"collision","title":"crash","lat":38.55,"lon":-121.74},
          {"id":"3","source":"police-x","category":"infra","type":"collision","title":"crash","lat":38.55,"lon":-121.74}]}"""
        val r = IncidentParsers.cityAlert(body, davis)
        assertEquals(1, r.size)
        assertEquals(IncidentKind.LANE_CLOSURE, r[0].kind)
    }
    @Test fun cityAlertIsAskedByViewAndCredited() {
        assertEquals("https://cityalert.live/api/incidents?bbox=-121.8,38.5,-121.7,38.6&category=infra&format=json&limit=400", IncidentFeeds.cityAlertUrl(IncidentBox(38.5, -121.8, 38.6, -121.7)))
        assertEquals("CityAlert.live", IncidentMath.credit(RoadIncident("c", IncidentKind.CLOSURE, 0.0, 0.0, "", source = "cityalert.live")))
        assertEquals(null, IncidentMath.credit(RoadIncident("w", IncidentKind.CLOSURE, 0.0, 0.0, "", source = "wzdx-wa")))
    }

    @Test fun weatherLayersAndWordingAndTheWiderMatch() {
        val body = """{"item2":[{"itemId":"20350","location":[38.5450,-121.7400],"title":"Heavy snow"}]}"""
        assertEquals(IncidentKind.WEATHER, IncidentParsers.castleRock("WeatherIncidents", body, "511.example.org", null).single().kind)
        val snow = RoadIncident("s", IncidentKind.WEATHER, 38.54450, -121.7400, "Unplowed road \u00b7 Covell Blvd", source = "one")
        assertEquals("Unplowed road reported ahead", IncidentMath.rowText(snow))
        // About 55 m beside the route: near enough for a weather report on a wide road, too far for a closure.
        val route = listOf(LatLng(38.54400, -121.7430), LatLng(38.54400, -121.7370))
        assertEquals(1, IncidentMath.onRoute(listOf(snow), route).size)
        assertEquals(0, IncidentMath.onRoute(listOf(snow.copy(kind = IncidentKind.CLOSURE)), route).size)
    }

    @Test fun catalogPicksFeedsByViewAndBuildsUrls() {
        val ids = IncidentFeeds.covering(IncidentBox(38.5, -121.8, 38.6, -121.7)).map { it.id }
        assertTrue("wzdx-test region has none", ids.isEmpty() || ids.none { it == "511ga.org" })
        val bc = IncidentFeeds.covering(IncidentBox(49.2, -123.3, 49.3, -123.0)).first { it.id == "drivebc.ca" }
        assertTrue(bc.urlsFor(IncidentBox(49.2, -123.3, 49.3, -123.0))[0].endsWith("&bbox=-123.3,49.2,-123.0,49.3"))
        val ga = IncidentFeeds.covering(IncidentBox(33.7, -84.5, 33.8, -84.3)).first { it.id == "511ga.org" }
        assertEquals("https://511ga.org/map/mapIcons/Incidents", ga.urlsFor(IncidentBox(33.7, -84.5, 33.8, -84.3))[0])
    }

    @Test fun fullClosureWinsOverAMentionedLaneAndWordsNeedBoundaries() {
        fun kind(desc: String) = IncidentParsers.open511("""{"events":[{"id":"k","status":"ACTIVE","event_type":"INCIDENT","description":"$desc","geography":{"type":"Point","coordinates":[-121.8,38.6]}}]}""", "s", null)[0].kind
        assertEquals(IncidentKind.CLOSURE, kind("All lanes closed after a crash near the junction."))
        assertEquals(IncidentKind.LANE_CLOSURE, kind("Right lane closed for repairs."))
        assertEquals(IncidentKind.ACCIDENT, kind("Crash at McLane Rd."))
        assertEquals(IncidentKind.CLOSURE, kind("Road closed due to a crash."))
    }

    @Test fun nzIntegerCoordinatesAndFutureFinnishWorkAreHandled() {
        val nz = """{"response":{"roadevent":[{"id":6,"eventType":"Crash","eventDescription":"","impact":"Delays","geometry":"POINT (175 -41)"}]}}"""
        assertEquals(1, IncidentParsers.nzta(nz, null).size)
        val fi = """{"features":[{"geometry":{"type":"Point","coordinates":[22.7,60.7]},"properties":{"situationId":"G2","announcements":[
            {"title":"Tie 1.","features":[],"timeAndDuration":{"startTime":"2026-12-20T00:00:00Z","endTime":"2026-12-30T22:00:00Z"}}]}}]}"""
        assertTrue(IncidentParsers.digitraffic(fi, null, now).isEmpty())
    }

    @Test fun aStretchCrossingTheRouteBetweenItsEndsStillCounts() {
        val route = listOf(LatLng(38.55, -121.80), LatLng(38.55, -121.70))
        val crossing = RoadIncident("x", IncidentKind.CLOSURE, 38.5600, -121.75, "", source = "s", line = listOf(LatLng(38.5600, -121.75), LatLng(38.5400, -121.75)))
        assertEquals(listOf("x"), IncidentMath.onRoute(listOf(crossing), route).map { it.id })
    }

    @Test fun datexReadsV3GmlLinesAndV2PointsInEnglishOnly() {
        val v3 = """<d2:payload xmlns:sit="s" xmlns:com="c" xmlns:loc="l">
          <sit:situationRecord xsi:type="sit:RoadOrCarriagewayOrLaneManagement" id="A1"><sit:validity><com:validityStatus>active</com:validityStatus>
            <com:validityTimeSpecification><com:overallEndTime>2026-12-01T00:00:00Z</com:overallEndTime></com:validityTimeSpecification></sit:validity>
            <sit:locationReference><loc:gmlLineString><loc:posList>38.50 -121.80 38.51 -121.79 38.52 -121.78</loc:posList></loc:gmlLineString></sit:locationReference>
            <sit:roadOrCarriagewayOrLaneManagementType>laneClosures</sit:roadOrCarriagewayOrLaneManagementType>
            <sit:generalPublicComment><com:comment><com:values><com:value lang="nl">Rijstrook dicht</com:value></com:values></com:comment></sit:generalPublicComment></sit:situationRecord>
          <sit:situationRecord xsi:type="sit:RoadOrCarriagewayOrLaneManagement" id="A2"><sit:locationReference><loc:pointCoordinates><loc:latitude>38.55</loc:latitude><loc:longitude>-121.75</loc:longitude></loc:pointCoordinates></sit:locationReference>
            <sit:roadOrCarriagewayOrLaneManagementType>roadClosed</sit:roadOrCarriagewayOrLaneManagementType></sit:situationRecord>
          <sit:situationRecord xsi:type="sit:RoadOrCarriagewayOrLaneManagement" id="A3"><sit:locationReference><loc:pointCoordinates><loc:latitude>38.55</loc:latitude><loc:longitude>-121.75</loc:longitude></loc:pointCoordinates></sit:locationReference>
            <sit:roadOrCarriagewayOrLaneManagementType>newRoadworksLayout</sit:roadOrCarriagewayOrLaneManagementType></sit:situationRecord>
          <sit:situationRecord xsi:type="sit:SpeedManagement" id="A4"><loc:pointCoordinates><loc:latitude>38.55</loc:latitude><loc:longitude>-121.75</loc:longitude></loc:pointCoordinates></sit:situationRecord>
          <sit:situationRecord xsi:type="sit:RoadOrCarriagewayOrLaneManagement" id="A5"><com:validityStatus>active</com:validityStatus><com:overallEndTime>2026-11-01T00:00:00Z</com:overallEndTime>
            <loc:latitude>38.55</loc:latitude><loc:longitude>-121.75</loc:longitude><sit:roadOrCarriagewayOrLaneManagementType>roadClosed</sit:roadOrCarriagewayOrLaneManagementType></sit:situationRecord>
        </d2:payload>"""
        val r = IncidentParsers.datex(v3, "ndw-test", davis, now)
        assertEquals(listOf("ndw-test:A1", "ndw-test:A2"), r.map { it.id })
        assertEquals(IncidentKind.LANE_CLOSURE, r[0].kind)
        assertEquals(3, r[0].line.size)
        assertEquals(IncidentKind.CLOSURE, r[1].kind)
        assertTrue(r.none { it.detail.contains("Rijstrook") || it.title.contains("Rijstrook") })
        val v2 = """<d2LogicalModel><situationRecord xsi:type="MaintenanceWorks" id="W1"><pointCoordinates><latitude>38.6</latitude><longitude>-121.7</longitude></pointCoordinates>
          <roadNumber>N-1</roadNumber></situationRecord><situationRecord xsi:type="Accident" id="W2"><pointCoordinates><latitude>38.61</latitude><longitude>-121.71</longitude></pointCoordinates></situationRecord></d2LogicalModel>"""
        val w = IncidentParsers.datex(v2, "cita-test", null, now)
        assertEquals(listOf(IncidentKind.CONSTRUCTION, IncidentKind.ACCIDENT), w.map { it.kind })
        assertEquals("N-1", w[0].title)
    }

    @Test fun quebecReadsFrenchWordingAsEnglishKinds() {
        val body = """{"features":[
          {"properties":{"identifiant":1,"entrave":"Circulation en alternance","numeroRoute":"117","localisation":"pont"},"geometry":{"type":"LineString","coordinates":[[-121.8,38.6],[-121.79,38.61]]}},
          {"properties":{"identifiant":"2","routeAutoroute":"25","entrave":"Tunnel ferm\u00e9 en direction NORD","identificationDesTravaux":"Travaux","debut":"2026/01/01 00:00:00","fin":"2026/12/31 23:59:00"},"geometry":{"type":"Point","coordinates":[-121.7,38.5]}},
          {"properties":{"identifiant":"3","entrave":"x","identificationDesTravaux":"Old","fin":"2026/01/05 00:00:00"},"geometry":{"type":"Point","coordinates":[-121.7,38.5]}}]}"""
        val r = IncidentParsers.quebec(body, "qc-test", davis, now)
        assertEquals(listOf(IncidentKind.LANE_CLOSURE, IncidentKind.CLOSURE), r.map { it.kind })
        assertEquals(listOf("Route 117", "Route 25"), r.map { it.title })
    }

    @Test fun routeNumbersReadTheWayPeopleSayThem() {
        assertEquals("I-5", IncidentParsers.roadName("005", "wzdx-wa"))
        assertEquals("SR 520", IncidentParsers.roadName("520", "wzdx-wa"))
        assertEquals("US 2", IncidentParsers.roadName("002", "wzdx-wa"))
        assertEquals("I-80", IncidentParsers.roadName("I-80", "wzdx-wa"))
        assertEquals("Route 7", IncidentParsers.roadName("7", "wzdx-x"))
    }

    @Test fun datexToleratesAttributedTagsAndPadsNothing() {
        val x = """<d2><sit:situationRecord xsi:type="sit:Accident" id="Z1"><loc:gmlLineString><loc:posList srsDimension="2">38.5 -121.8 38.6 -121.7</loc:posList></loc:gmlLineString>
          <loc:roadNumber lang="fr">N0020</loc:roadNumber></sit:situationRecord></d2>"""
        val r = IncidentParsers.datex(x, "t", null, now)
        assertEquals(1, r.size); assertEquals("N20", r[0].title); assertEquals(2, r[0].line.size)
    }

    @Test fun calgaryReadsActiveRowsAndDropsStaleOnes() {
        val body = """[
          {"id":"1","incident_info":"2nd Street at B Street","description":"Two vehicle incident. Blocking right lane","latitude":"38.5440","longitude":"-121.7440","modified_dt_utc":"2026-11-29T11:30:00.000"},
          {"id":"2","incident_info":"I-80","description":"Drifting snow and icy road surface","latitude":"38.5400","longitude":"-121.7300","modified_dt_utc":"2026-11-29T11:10:00.000"},
          {"id":"3","incident_info":"5th Street","description":"Multi-vehicle collision","latitude":"38.5460","longitude":"-121.7400","modified_dt_utc":"2026-11-29T10:00:00.000"},
          {"id":"4","incident_info":"Old row","description":"Old crash","latitude":"38.5400","longitude":"-121.7400","modified_dt_utc":"2026-11-27T01:00:00.000"}]"""
        val r = IncidentParsers.calgary(body, "city-test", davis, now)
        assertEquals(listOf(IncidentKind.LANE_CLOSURE, IncidentKind.WEATHER, IncidentKind.ACCIDENT), r.map { it.kind })
        assertEquals("2nd Street at B Street", r[0].title)
    }

    @Test fun southAustraliaReadsIncidentsAndClosureLines() {
        val inc = """{"features":[{"id":1,"geometry":{"type":"Point","coordinates":[138.6,-34.9]},"properties":{"rec_type":"COLLISION","incident_id":7,"description":"Collision","local_road":"MAIN NORTH RD"}}]}"""
        val clo = """{"features":[{"id":2,"geometry":{"type":"LineString","coordinates":[[138.6,-34.9],[138.61,-34.91]]},"properties":{"plot_type":"RD_CLOSURE","ESRI_OID":"2","local_road_name":"BELTON ROAD"}}]}"""
        val a = IncidentParsers.southAustralia(inc, "sa-test", null)[0]; val c = IncidentParsers.southAustralia(clo, "sa-test", null)[0]
        assertEquals(IncidentKind.ACCIDENT, a.kind); assertEquals("Main North Rd", a.title)
        assertEquals(IncidentKind.CLOSURE, c.kind); assertEquals(2, c.line.size)
    }

    /** Nevada's closures reply of 2026-12-26 as it came, and a route along West 4th Street in Reno past its first closure
     *  (the on-ramp to I-80 westbound). */
    @Test fun aRoutePastAListedClosureFindsIt() {
        val body = """{"item1":{"url":"/Generated/Content/Images/511/map_closure.svg","size":[29,35],"origin":[0,0],"anchor":[12,34],"zindex":20,"preventClustering":false,"isClickable":true},"item2":[{"itemId":"202501","location":[39.5155,-119.91576],"icon":{},"title":""},{"itemId":"321024","location":[37.5857699279224,-114.536561300417],"icon":{},"title":""}]}"""
        val all = IncidentParsers.castleRock("Closures", body, "www.nvroads.com", null)
        val route = listOf(
            LatLng(39.51435, -119.912381), LatLng(39.514824, -119.914159), LatLng(39.515004, -119.914833), LatLng(39.515343, -119.916136),
            LatLng(39.515453, -119.916548), LatLng(39.515707, -119.917474), LatLng(39.516084, -119.918959),
        )
        assertEquals(listOf("www.nvroads.com/Closures/202501"), IncidentMath.onRoute(all, route).map { it.id })
    }
}
