package app.vela.core.hazard

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The national feeds outside the US. Fixtures are trimmed copies of live replies read 2026-11-29. */
class WorldAlertsTest {

    private val now = 1_795_900_000_000L // 2026-11-28T..Z, before every expiry below
    private val far = "2027-06-01T00:00:00+00:00"

    private fun cap(event: String, headline: String, severity: String, lang: String = "en", poly: String = "-42.1,171.3 -42.0,171.5 -41.9,171.4 -42.1,171.3") = """
        <alert xmlns="urn:oasis:names:tc:emergency:cap:1.2"><identifier>nz.1</identifier><sender>x</sender>
        <sent>2026-11-29T10:02:34+13:00</sent><status>Actual</status><msgType>Alert</msgType><scope>Public</scope>
        <info><language>$lang</language><category>Met</category><event>$event</event><urgency>Future</urgency>
        <severity>$severity</severity><certainty>Possible</certainty><expires>$far</expires>
        <senderName>MetService</senderName><headline>$headline</headline><description>Rain &amp; wind.</description>
        <area><areaDesc>Gray and Buller</areaDesc><polygon>$poly</polygon></area></info>
        <Signature xmlns="http://www.w3.org/2000/09/xmldsig#"><X>drop</X></Signature></alert>
    """.trimIndent()

    @Test fun capWatchIsParsedButNeverShown() {
        val h = WorldAlertParser.parseCap(cap("rain", "Heavy Rain Watch", "Minor"), "MetService", "nz", now).single()
        assertEquals(HazardSource.CAP, h.source)
        assertEquals("Heavy Rain Watch", h.title) // event "rain" is too short to be a title, the headline is used
        assertEquals(HazardKind.FLOOD, h.kind)
        assertEquals("MetService", h.issuer)
        assertEquals("Rain & wind.", h.description)
        assertFalse(HazardPolicy.isShown(h))
    }

    @Test fun capOrangeRainWarningIsShownAndCoversItsOutline() {
        val h = WorldAlertParser.parseCap(cap("rain", "Heavy Rain Warning", "Severe"), "MetService", "nz", now).single()
        assertTrue(HazardPolicy.isShown(h))
        assertTrue(HazardPolicy.coversPoint(h, -42.0, 171.4))
        assertFalse(HazardPolicy.coversPoint(h, -43.5, 171.4))
        val covering = HazardPolicy.coveringPoint(listOf(h), -42.0, 171.4, now)
        assertEquals(listOf(h.id), covering.map { it.id })
        assertTrue(HazardPolicy.coveringPoint(listOf(h), 38.5, -121.7, now).isEmpty()) // Davis
    }

    @Test fun capEndNoticeCancelAndExpiredAreDropped() {
        assertTrue(WorldAlertParser.parseCap(cap("rain", "Heavy Rain Warning", "Severe").replace("Alert</msgType>", "Cancel</msgType>"), "x", "nz", now).isEmpty())
        assertTrue(WorldAlertParser.parseCap(cap("rain", "Heavy Rain Warning", "Severe").replace(far, "2020-01-01T00:00:00+00:00"), "x", "nz", now).isEmpty())
        assertTrue(WorldAlertParser.parseCap(cap("rain", "Heavy Rain Warning", "Severe").replace("<status>Actual", "<status>Test"), "x", "nz", now).isEmpty())
        val lifted = WorldAlertParser.parseCap(cap("rain", "Heavy Rain Warning lifted", "Severe"), "x", "nz", now).single()
        assertFalse(HazardPolicy.isShown(lifted))
        // No outline: nothing to say where it applies, so nothing is kept.
        assertTrue(WorldAlertParser.parseCap(cap("rain", "Heavy Rain Warning", "Severe").replace(Regex("<polygon>.*</polygon>"), ""), "x", "nz", now).isEmpty())
    }

    @Test fun capPicksTheEnglishInfoAndMergesEveryArea() {
        val xml = """
            <alert xmlns="urn:oasis:names:tc:emergency:cap:1.2"><identifier>es.1</identifier><status>Actual</status><msgType>Alert</msgType><scope>Public</scope>
            <info><language>es-ES</language><event>Aviso de lluvias de nivel naranja</event><severity>Severe</severity><expires>$far</expires>
            <area><areaDesc>Litoral</areaDesc><polygon>43.2,-4.5 43.3,-4.5 43.3,-4.4 43.2,-4.5</polygon></area></info>
            <info><language>en-GB</language><event>Orange rain warning</event><severity>Severe</severity><expires>$far</expires>
            <area><areaDesc>Coast A</areaDesc><polygon>43.2,-4.5 43.3,-4.5 43.3,-4.4 43.2,-4.5</polygon></area>
            <area><areaDesc>Coast B</areaDesc><polygon>43.0,-4.0 43.1,-4.0 43.1,-3.9 43.0,-4.0</polygon></area></info></alert>
        """.trimIndent()
        val h = WorldAlertParser.parseCap(xml, "AEMET", "es", now).single()
        assertEquals("Orange rain warning", h.title)
        assertEquals(2, h.polygons.size)
        assertEquals("Coast A; Coast B", h.areaDesc)
        assertTrue(HazardPolicy.isShown(h))
    }

    @Test fun capCircleBecomesAnOutline() {
        val xml = cap("Flash Flood Warning", "Flash Flood Warning", "Extreme").replace(Regex("<polygon>.*</polygon>"), "<circle>38.5,-121.7 5</circle>")
        val h = WorldAlertParser.parseCap(xml, "x", "t", now).single()
        assertTrue(HazardPolicy.coversPoint(h, 38.5, -121.7))
        assertFalse(HazardPolicy.coversPoint(h, 38.7, -121.7))
    }

    private fun atomEntry(event: String, severity: String, polygon: String = "51.0,-1.0 51.2,-1.0 51.2,-0.8 51.0,-1.0") = """
        <feed xmlns="http://www.w3.org/2005/Atom" xmlns:cap="urn:oasis:names:tc:emergency:cap:1.2">
        <link type="text/html" rel="alternate" href="https://meteoalarm.org"/>
        <entry><cap:polygon>$polygon</cap:polygon>
        <cap:areaDesc>Central &amp; South</cap:areaDesc><cap:event>$event</cap:event>
        <cap:sent>2026-11-28T11:41:55+00:00</cap:sent><cap:expires>$far</cap:expires><cap:onset>2026-11-30T03:00:00+00:00</cap:onset>
        <cap:certainty>Likely</cap:certainty><cap:severity>$severity</cap:severity><cap:urgency>Future</cap:urgency>
        <cap:message_type>Alert</cap:message_type><cap:status>Actual</cap:status><cap:identifier>GB_1</cap:identifier>
        <link title="United Kingdom" rel="related" href="https://meteoalarm.org?region=UK" hreflang="en"/>
        <id>https://feeds.meteoalarm.org/api/v1/warnings/feeds-united-kingdom/abc?index_polygon=0</id>
        <title>$event issued for United Kingdom</title></entry></feed>
    """.trimIndent()

    @Test fun meteoAlarmYellowAmberAndRedAllShow() {
        val yellow = WorldAlertParser.parseMeteoAlarmAtom(atomEntry("Yellow rain warning", "Moderate"), "Met Office", "ma-uk", now).single()
        assertEquals(HazardKind.FLOOD, yellow.kind)
        assertTrue(HazardPolicy.isShown(yellow)) // every level Google shows, yellow included
        val amber = WorldAlertParser.parseMeteoAlarmAtom(atomEntry("Amber rain warning", "Severe"), "Met Office", "ma-uk", now).single()
        assertTrue(HazardPolicy.isShown(amber))
        assertEquals("https://meteoalarm.org?region=UK", amber.url)
        assertEquals("Central & South", amber.areaDesc)
        assertTrue(HazardPolicy.coversPoint(amber, 51.1, -0.95))
        val wind = WorldAlertParser.parseMeteoAlarmAtom(atomEntry("Red wind warning", "Extreme"), "Met Office", "ma-uk", now).single()
        assertTrue(HazardPolicy.isShown(wind)) // every hazard type shows, not only flood-class
    }

    @Test fun meteoAlarmEntryWithNoOutlineIsDropped() {
        val xml = atomEntry("Amber rain warning", "Severe").replace(Regex("<cap:polygon>.*</cap:polygon>"), "<cap:geocode><valueName>EMMA_ID</valueName><value>FR088</value></cap:geocode>")
        assertTrue(WorldAlertParser.parseMeteoAlarmAtom(xml, "x", "ma-fr", now).isEmpty())
    }

    @Test fun feedItemsReadRssAndAtomLinks() {
        val rss = "<rss><channel><item><title>Heavy Rain Warning</title><link>https://a.example/cap?id=1</link><description>x</description></item></channel></rss>"
        assertEquals("https://a.example/cap?id=1", WorldAlertParser.parseFeedItems(rss).single().link)
        val atom = """<feed><entry><title>Rainstorm</title><link rel="self" href="https://self"/><link rel="alternate" type="application/cap+xml" href="https://b.example/1.xml"/><summary>s</summary></entry></feed>"""
        val item = WorldAlertParser.parseFeedItems(atom).single()
        assertEquals("https://b.example/1.xml", item.link)
        assertEquals("Rainstorm", item.title)
    }

    @Test fun dwdHeavyRainCountyReadsIntoTheModel() {
        val json = """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[11.0,47.5],[11.5,47.5],[11.5,48.0],[11.0,48.0],[11.0,47.5]]]},
            "properties":{"IDENTIFIER":"2.49.0.0.276.0.DWD.PVW.1","GC_WARNCELLID":"809180","STATUS":"Actual","MSGTYPE":"Alert","EC_GROUP":"RAIN","EVENT":"STARKREGEN",
            "SEVERITY":"Severe","URGENCY":"Immediate","CERTAINTY":"Likely","EXPIRES":"2027-06-01T00:00:00Z","SENT":"2026-11-28T11:38:00Z","HEADLINE":"Amtliche WARNUNG vor STARKREGEN",
            "DESCRIPTION":"Es tritt Starkregen auf.","AREADESC":"Kreis Weilheim-Schongau","SENDERNAME":"Deutscher Wetterdienst","WEB":"https://dwd.de/warnungen"}}]}"""
        val h = WorldAlertParser.parseDwd(json, now).single()
        assertEquals("Heavy Rain Warning", h.title)
        assertEquals("Deutscher Wetterdienst", h.issuer)
        assertTrue(HazardPolicy.isShown(h))
        assertTrue(HazardPolicy.coversPoint(h, 47.7, 11.2))
    }

    @Test fun dwdGermanEventTypesGetEnglishTitles() {
        fun dwd(event: String, severity: String) = """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[11.0,47.5],[11.5,47.5],[11.5,48.0],[11.0,48.0],[11.0,47.5]]]},
            "properties":{"IDENTIFIER":"x1","GC_WARNCELLID":"1","STATUS":"Actual","MSGTYPE":"Alert","EC_GROUP":"WIND","EVENT":"$event",
            "SEVERITY":"$severity","EXPIRES":"2027-06-01T00:00:00Z","AREADESC":"Kreis Test"}}]}"""
        assertEquals("Moderate Thunderstorm Warning", WorldAlertParser.parseDwd(dwd("GEWITTER", "Moderate"), now).single().title)
        assertEquals("Severe Gale Gusts Warning", WorldAlertParser.parseDwd(dwd("STURMBÖEN", "Severe"), now).single().title)
        assertEquals("Moderate Black Ice Warning", WorldAlertParser.parseDwd(dwd("GLATTEIS", "Moderate"), now).single().title)
        assertEquals("Moderate Snowfall Warning", WorldAlertParser.parseDwd(dwd("STARKER SCHNEEFALL", "Moderate"), now).single().title)
        assertEquals("Moderate Weather Warning", WorldAlertParser.parseDwd(dwd("UNBEKANNTES EREIGNIS", "Moderate"), now).single().title)
    }

    @Test fun victoriaFloodWarningReadsItsGeometryCollection() {
        val json = """{"features":[{"geometry":{"type":"GeometryCollection","geometries":[{"type":"Point","coordinates":[145.8,-38.0]},
            {"type":"Polygon","coordinates":[[[145.0,-38.0],[146.0,-38.0],[146.0,-37.0],[145.0,-37.0],[145.0,-38.0]]]}]},
            "properties":{"feedType":"warning","id":"43811","sourceTitle":"Watch and Act","location":"Bunyip River","created":"2026-11-29T16:58:21+11:00","updated":"2026-11-29T16:58:19+11:00",
            "webBody":"<div>A&nbsp;<b>Flood Warning</b> has been issued.</div>","cap":{"event":"Riverine Flood","severity":"Severe","urgency":"Expected","certainty":"Likely","senderName":"State Emergency Service"}}}]}"""
        val h = WorldAlertParser.parseVic(json, now).single()
        assertEquals("au-vic:43811", h.id)
        assertEquals(HazardKind.FLOOD, h.kind)
        assertTrue(HazardPolicy.isShown(h))
        assertTrue(HazardPolicy.coversPoint(h, -37.5, 145.5))
        assertEquals("State Emergency Service", h.issuer)
    }

    @Test fun jmaReplayKeepsOnlyLiveFloodClassAreas() {
        val kClear = "解除" // cancelled
        val reports = """[
          {"controlDatetime":"2026-11-28T01:00:00Z","reportDatetime":"2026-11-28T10:00:00+09:00","warning":{"class10Items":[
            {"areaCode":"130010","kinds":[{"code":"03","status":"X"},{"code":"15","status":"Y"}]},
            {"areaCode":"140010","kinds":[{"code":"04","status":"X"}]}]}},
          {"controlDatetime":"2026-11-28T05:00:00Z","reportDatetime":"2026-11-28T14:00:00+09:00","warning":{"class10Items":[
            {"areaCode":"140010","kinds":[{"code":"04","status":"$kClear"}]},
            {"areaCode":"150010","kinds":[{"code":"33","status":"X"}]}]}}]"""
        val nowMs = java.time.OffsetDateTime.parse("2026-11-28T15:00:00+09:00").toInstant().toEpochMilli()
        val active = WorldAlertParser.parseJmaActive(reports, nowMs)
        assertEquals(setOf("130010", "150010"), active.keys)
        assertEquals(listOf("03"), active["130010"])
        // The same reports a day and a half later are stale data, not warnings.
        assertTrue(WorldAlertParser.parseJmaActive(reports, nowMs + 40 * 3_600_000L).isEmpty())
        val areas = """{"features":[
          {"properties":{"code":"130010","enName":"Tokyo Region"},"geometry":{"type":"MultiPolygon","coordinates":[[[[139.0,35.0],[140.0,35.0],[140.0,36.0],[139.0,35.0]]]]}},
          {"properties":{"code":"150010","name":"x"},"geometry":{"type":"MultiPolygon","coordinates":[[[[137.0,37.0],[138.0,37.0],[138.0,38.0],[137.0,37.0]]]]}}]}"""
        val hz = WorldAlertParser.parseJma(active, areas, nowMs).sortedBy { it.id }
        assertEquals(listOf("Heavy Rain Warning", "Heavy Rain Emergency Warning"), hz.map { it.title })
        assertEquals(HazardSeverity.EXTREME, hz[1].severity)
        assertTrue(hz.all { HazardPolicy.isShown(it) })
    }

    @Test fun registryPicksTheFeedsThatCoverAPlace() {
        fun ids(lat: Double, lng: Double) = WorldAlertFeeds.covering(listOf(HazardPolicy.Box(lat, lng, lat, lng))).map { it.id }
        assertTrue("ma-uk" in ids(51.5, -0.12))
        assertTrue("kr-kma" in ids(37.56, 126.98))
        assertTrue("hk-hko" in ids(22.3, 114.17))
        assertTrue("sg-mss" in ids(1.3, 103.8))
        assertTrue("nz-metservice" in ids(-41.3, 174.8))
        assertTrue("ma-de" in ids(52.5, 13.4)) // Germany now comes from the MeteoAlarm map service, all hazard types
        assertTrue("ma-es" in ids(40.4, -3.7))
        assertTrue("jp-jma" in ids(35.7, 139.7))
        assertTrue("au-vic" in ids(-37.8, 145.0))
        assertTrue("ca-eccc" in ids(43.65, -79.38))
        assertTrue(ids(38.55, -121.74).isEmpty()) // Davis: NWS covers it, no national feed does
    }

    @Test fun theExistingContractIsUntouched() {
        val flood = Hazard("e", HazardSource.ECCC, HazardKind.FLOOD, HazardSeverity.SEVERE, "Flood Warning")
        assertFalse(HazardPolicy.isShown(flood))
        assertEquals(listOf(HazardSource.NWS), HazardPolicy.sourcesToFetch(inUs = true))
        assertNull(HazardPolicy.areaLabel(null))
        assertEquals(HazardPolicy.CAP_TTL_MS, HazardPolicy.ttlFor(HazardSource.CAP))
    }

    @Test fun aRouteAndItsDestinationSeeAWorldAlertThroughRouteCrosses() {
        val h = WorldAlertParser.parseCap(cap("rain", "Heavy Rain Warning", "Severe"), "MetService", "nz", now).single()
        val through = listOf(LatLng(-42.5, 171.2), LatLng(-41.8, 171.6))
        val to = listOf(LatLng(-43.0, 171.0), LatLng(-42.0, 171.4)) // ends inside it
        val past = listOf(LatLng(-43.0, 170.0), LatLng(-42.5, 170.0))
        assertTrue(HazardPolicy.routeCrosses(h, through))
        assertTrue(HazardPolicy.routeCrosses(h, to))
        assertFalse(HazardPolicy.routeCrosses(h, past))
    }
}
