package app.vela.core.hazard

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** The website sources (MeteoAlarm map service, CWA Taiwan, INMET Brazil) and the widened shown rule. */
class WorldAlertSourcesTest {

    private val now = 1_795_900_000_000L // 2026-11-28, inside every window below

    // A real MeteoAlarm `areas` tile (zoom 5, column 13, row 7, one area), read 2026-11-29.
    private val tile = Base64.getDecoder().decode(
        "GoEFCgVpY29ucxIZCI2/hccCEggAAAEBAgIDAxgBIgUJnj3cRBIZCI6/hccCEggABAEBAgUDAxgBIgUJpD3ARBIZCI+/hccCEggABgEBAgcDAxgBIgUJtj2qRBIZCJC/hccCEggACAEBAgkDAxgBIgUJ0D2cRBIZCJG/hccCEggACgEBAgsDAxgBIgUJ7j2cRBIZCJK/hccCEggADAEBAg0DAxgBIgUJiD6qRBIZCJO/hccCEggADgEBAg8DAxgBIgUJmj7ARBIZCJS/hccCEggAEAEBAhEDAxgBIgUJ7j2cRRIZCJW/hccCEggAEgEBAhMDAxgBIgUJiD6QRRIZCJa/hccCEggAFAEBAhUDAxgBIgUJpD34RBIZCJi/hccCEggAFgEBAhcDAxgBIgUJ0D2cRRIZCJm/hccCEggAGAEBAhkDAxgBIgUJtj2QRRIZCJq/hccCEggAGgEBAhsDAxgBIgUJmj74RBIZCJu/hccCEggAHAEBAh0DAxgBIgUJoD7cRBoHaWNvbl9pZBoDZmlkGgd0eXBlX2lkGgpmZWF0dXJlX2lkIgYojb+FxwIiBiiMv4XHAiICKAEiJgokMDIzYWE4NzgtNDllZi00MTdmLThiYzYtM2EwYzhhODgxYWE3IgYojr+FxwIiAigCIgYoj7+FxwIiAigDIgYokL+FxwIiAigEIgYokb+FxwIiAigFIgYokr+FxwIiAigGIgYok7+FxwIiAigHIgYolL+FxwIiAigIIgYolb+FxwIiAigJIgYolr+FxwIiAigKIgYomL+FxwIiAigMIgYomb+FxwIiAigNIgYomr+FxwIiAigOIgYom7+FxwIiAigPKIAgeAIajAEKBWFyZWFzEi8IjL+FxwISBgAAAQECAhgDIh0JzDyqPzqmAUrUAVqmA+QGAE6dCwBUywGuA68DDxoEdXVpZBoEZmlkZBoLcmVnaW9uX2NvZGUiJgokMDIzYWE4NzgtNDllZi00MTdmLThiYzYtM2EwYzhhODgxYWE3IgYojL+FxwIiBAoCSVMogCB4Ag==",
    )
    private val tileArea = "023aa878-49ef-417f-8bc6-3a0c8a881aa7"

    @Test fun vectorTileOfARealMeteoAlarmAreaReadsIntoItsOutline() {
        val shapes = MeteoAlarmVis.shapesIn(tile, 13, 7, setOf(tileArea))
        val polys = shapes[tileArea]
        assertNotNull(polys)
        val ring = polys!!.first().first()
        assertTrue(ring.first() == ring.last())
        assertEquals(65.9465, ring.minOf { it.lat }, 0.002)
        assertEquals(66.5603, ring.maxOf { it.lat }, 0.002)
        assertEquals(-23.9749, ring.minOf { it.lng }, 0.002)
        assertEquals(-22.0001, ring.maxOf { it.lng }, 0.002)
        assertTrue(MeteoAlarmVis.shapesIn(tile, 13, 7, setOf("other")).isEmpty())
        assertTrue(MeteoAlarmVis.shapesIn(byteArrayOf(1, 2, 3), 0, 0, setOf(tileArea)).isEmpty()) // not a tile: nothing, no throw
    }

    @Test fun tileOfAPlaceAndTheWholeCopyOfASharedArea() {
        assertEquals(15 to 10, MvtReader.tileOf(51.5, -0.12, 5))
        assertEquals(1 to 1, MvtReader.tileOf(0.0, 0.0, 1))
        val small = listOf(listOf(listOf(LatLng(0.0, 0.0), LatLng(0.0, 1.0), LatLng(1.0, 1.0), LatLng(0.0, 0.0))))
        val big = listOf(listOf(listOf(LatLng(0.0, 0.0), LatLng(0.0, 1.0), LatLng(1.0, 1.0), LatLng(1.0, 0.0), LatLng(0.0, 0.0))))
        assertEquals(big, MeteoAlarmVis.richer(small, big))
        assertEquals(big, MeteoAlarmVis.richer(big, small))
        assertEquals(small, MeteoAlarmVis.richer(null, small))
    }

    private val square = listOf(listOf(listOf(LatLng(45.0, 5.0), LatLng(45.0, 6.0), LatLng(46.0, 6.0), LatLng(46.0, 5.0), LatLng(45.0, 5.0))))

    private val regionalJson = """{"areas":[
        {"bb":[[5.0,45.0],[6.0,46.0]],"featureId":"f1","name":"Haute-Savoie"},
        {"bb":[[7.0,45.0],[8.0,46.0]],"featureId":"f2","name":"Doubs"},
        {"bb":[[9.0,45.0],[10.0,46.0]],"featureId":"f3","name":"No outline"}],
        "hazards":[{"count":1,"featureId":"f1","frame":1,"levelId":3,"typeId":2},
        {"count":1,"featureId":"f1","frame":1,"levelId":2,"typeId":1},
        {"count":1,"featureId":"f1","frame":1,"levelId":3,"typeId":1},
        {"count":1,"featureId":"f2","frame":1,"levelId":1,"typeId":6},
        {"count":1,"featureId":"f3","frame":1,"levelId":3,"typeId":1},
        {"count":1,"featureId":"f2","frame":1,"levelId":4,"typeId":3}]}"""

    private val detailJson = """{"warnings":[{"id":"w","name":"x","description":{"en":"Snow 5-10 cm.","fr":"Neige"},"sent":"2026-11-28T10:00:00.000000Z",
        "instruction":{"en":"Drive carefully."},"startDate":"2026-11-28T12:00:00.000000Z","endDate":"2027-06-01T00:00:00.000000Z","featureId":"f1","levelId":3,
        "originator":{"name":"Meteo-France","url":"http://vigilance.example"},"regionCode":"FR","typeId":2}]}"""

    @Test fun meteoAlarmWarningsAreBuiltOnePerAreaAndType() {
        val regional = MeteoAlarmVis.parseRegional(regionalJson)!!
        assertEquals(5, regional.active.size) // level 4 is not a warning level
        val details = MeteoAlarmVis.parseDetails(detailJson)
        val hz = MeteoAlarmVis.build(
            "FR", regional,
            shapes = { id -> if (id == "f3") null else square },
            details = { id -> if (id == "f1") details else emptyList() },
            nowMs = now,
        ).sortedBy { it.id }
        // f1 snow (Moderate), f1 wind (the worse of Severe and Moderate), f2 low temperature (Extreme); f3 has no outline.
        assertEquals(listOf("ma-FR:f1:1", "ma-FR:f1:2", "ma-FR:f2:6"), hz.map { it.id })
        val snow = hz[1]
        assertEquals("Moderate Snow and Ice Warning", snow.title) // the way Google writes MeteoAlarm yellow
        assertEquals(HazardSeverity.MODERATE, snow.severity)
        assertEquals(HazardKind.WINTER, snow.kind)
        assertEquals("Snow 5-10 cm.", snow.description)
        assertEquals("Drive carefully.", snow.instruction)
        assertEquals("Meteo-France", snow.issuer)
        assertEquals("Haute-Savoie", snow.areaDesc)
        assertEquals("http://vigilance.example", snow.url)
        // The two types of f1 do not share a label spot; the first sits on the area's center.
        assertTrue(hz[0].point != hz[1].point)
        assertEquals(HazardPolicy.largestRingCentroid(square), hz[0].point)
        assertEquals("Severe Wind Warning", hz[0].title)
        assertEquals("MeteoAlarm", hz[0].issuer) // no text read for it yet
        assertEquals(HazardSeverity.EXTREME, hz[2].severity)
        assertTrue(hz.all { HazardPolicy.isShown(it) })
        assertTrue(HazardPolicy.coversPoint(snow, 45.5, 5.5))
        assertFalse(HazardPolicy.coversPoint(snow, 47.0, 5.5))
        assertEquals(hz.map { it.id }.toSet(), HazardPolicy.coveringPoint(hz, 45.5, 5.5, now).map { it.id }.toSet())
    }

    @Test fun anExpiredMeteoAlarmTextDropsTheWarningAndABadReplyIsNull() {
        val regional = MeteoAlarmVis.parseRegional(regionalJson)!!
        val old = MeteoAlarmVis.parseDetails(detailJson.replace("2027-06-01", "2020-01-01"))
        val hz = MeteoAlarmVis.build("FR", regional, { square }, { if (it == "f1") old else emptyList() }, now)
        assertFalse(hz.any { it.id == "ma-FR:f1:2" })
        assertNull(MeteoAlarmVis.parseRegional("not json"))
        assertTrue(MeteoAlarmVis.parseDetails("not json").isEmpty())
    }

    @Test fun theShownRuleTakesEveryHazardTypeAtModerateOrWorse() {
        fun h(sev: HazardSeverity, title: String, kind: HazardKind = HazardKind.WIND) =
            Hazard("x", HazardSource.CAP, kind, sev, title)
        assertTrue(HazardPolicy.isShown(h(HazardSeverity.MODERATE, "Moderate Wind Warning")))
        assertTrue(HazardPolicy.isShown(h(HazardSeverity.EXTREME, "Red fog warning", HazardKind.OTHER)))
        assertTrue(HazardPolicy.isShown(h(HazardSeverity.SEVERE, "Dry Air Watch (DAA)", HazardKind.OTHER)))
        assertFalse(HazardPolicy.isShown(h(HazardSeverity.MINOR, "Green wind advisory")))
        assertFalse(HazardPolicy.isShown(h(HazardSeverity.UNKNOWN, "Wind")))
        assertFalse(HazardPolicy.isShown(h(HazardSeverity.SEVERE, "Wind and Waves Clear(WWL)")))
        assertFalse(HazardPolicy.isShown(h(HazardSeverity.SEVERE, "Snow warning lifted")))
        assertEquals(HazardKind.WINTER, WorldAlertRules.kindFor("Snow Ice"))
        assertEquals(HazardKind.HEAT, WorldAlertRules.kindFor("High Temperature"))
        assertEquals(HazardKind.FLOOD, WorldAlertRules.kindFor("Heavy rain"))
        assertEquals(HazardKind.WIND, WorldAlertRules.kindFor("Strong wind"))
        assertEquals(HazardKind.THUNDERSTORM, WorldAlertRules.kindFor("Severe Thunderstorm Alert"))
        // Word starts, not bare substrings (Gemini review): "advice" is not ice, "Ukraine" is not rain, "Extended" is not an end notice.
        assertEquals(HazardKind.OTHER, WorldAlertRules.kindFor("Dust advice from the Weather Service"))
        assertEquals(HazardKind.OTHER, WorldAlertRules.kindFor("Ukraine terrain notice"))
        assertEquals(HazardKind.WINTER, WorldAlertRules.kindFor("Freezing Rain"))
        assertEquals(HazardKind.MARINE, WorldAlertRules.kindFor("Storm Surge Warning"))
        assertTrue(HazardPolicy.isShown(h(HazardSeverity.SEVERE, "Extended Heat Warning", HazardKind.HEAT)))
        assertFalse(HazardPolicy.isShown(h(HazardSeverity.SEVERE, "Entwarnung Sturm")))
    }

    private val warnJs = """var WarnTown = {
	'63':{
		'T':[],
		'C':[],
		'G':[]
	},
	'68':{
		'T':['W25-1'],
		'C':['W25-1'],
		'G':[],
		'M':[]
	},
	'10013':{
		'T':['W25-2'],
		'C':['W25-2'],
		'G':[],
		'H':['W26-1'],
		'M':[]
	}
};"""

    private val contentJs = """var Rt = '1';
var WarnAll = ['W25','FIFOWS'];
var WarnContent = {
	'W25':{
		'C':{
			'title':'chinese',
			'issued':'2026/11/29 10:31',
			'validto':'2026/11/30 23:00',
			'content':'zh',
			'content_web':'zh web',
			'note':['a']
		},
		'E':{
			'title':'Strong Wind Advisory',
			'issued':'2026/11/29 10:31',
			'validto':'2026/11/30 23:00',
			'content':'Short.',
			'content_web':'Issued Time: 11/29 10:31\n\nOrange: it\'s windy.',
			'note':['n']
		}
	}
};
var WarnContent_W32 = [];"""

    private val outlines = """{"type":"FeatureCollection","features":[
        {"type":"Feature","properties":{"shapeName":"Pingtung County"},"geometry":{"type":"Polygon","coordinates":[[[120.3,22.0],[121.0,22.0],[121.0,23.0],[120.3,23.0],[120.3,22.0]]]}},
        {"type":"Feature","properties":{"shapeName":"Taoyuan"},"geometry":{"type":"Polygon","coordinates":[[[121.0,24.7],[121.5,24.7],[121.5,25.1],[121.0,25.1],[121.0,24.7]]]}}]}"""

    @Test fun cwaReadsTheWarningPageDataOntoCountyOutlines() {
        val active = CwaTaiwan.parseActive(warnJs)
        assertEquals(setOf("68", "10013"), active.keys)
        assertEquals(setOf("W25-2", "W26-1"), active["10013"])
        val content = CwaTaiwan.parseContent(contentJs)
        assertEquals("Strong Wind Advisory", content["W25"]!!.title)
        assertTrue(content["W25"]!!.text.contains("Orange: it's windy."))
        // 2026-11-29 10:31 in Taiwan is 02:31 UTC.
        assertEquals(java.time.OffsetDateTime.parse("2026-11-29T02:31:00Z").toInstant().toEpochMilli(), content["W25"]!!.issuedMs)
        val hz = CwaTaiwan.build(active, content, outlines, now).sortedBy { it.id }
        assertEquals(listOf("tw-cwa:10013:W25", "tw-cwa:10013:W26", "tw-cwa:68:W25"), hz.map { it.id })
        val orange = hz[0]
        assertEquals("Strong Wind Advisory", orange.title)
        assertEquals(HazardSeverity.SEVERE, orange.severity)
        assertEquals("Pingtung County", orange.areaDesc)
        assertEquals("Central Weather Administration", orange.issuer)
        assertEquals(HazardSeverity.MODERATE, hz[1].severity)
        assertEquals(HazardKind.FLOOD, hz[1].kind)
        assertEquals("", hz[1].description) // no bulletin for rain in this fixture
        assertTrue(hz.all { HazardPolicy.isShown(it) })
        assertTrue(HazardPolicy.coversPoint(orange, 22.5, 120.6))
        // After the bulletin's valid-to time nothing is left.
        val late = java.time.OffsetDateTime.parse("2026-12-01T00:00:00Z").toInstant().toEpochMilli()
        assertTrue(CwaTaiwan.build(active, content, outlines, late).none { it.id.endsWith(":W25") })
        assertEquals("https://x/y.geojson", CwaTaiwan.shapeUrl("""{"simplifiedGeometryGeoJSON":"https://x/y.geojson"}"""))
        assertNull(CwaTaiwan.shapeUrl("""{"simplifiedGeometryGeoJSON":"http://insecure"}"""))
    }

    private fun inmet(descr: String, sev: String, extra: String = "") = """{"hoje":[{"id":56532,"id_aviso":1,"data_inicio":"2026-11-28T00:00:00.000Z","hora_inicio":"00:00",
        "data_fim":"2026-12-30T00:00:00.000Z","hora_fim":"23:59","poligono":"{\"type\":\"Polygon\",\"coordinates\":[[[-47.0,-23.0],[-46.0,-23.0],[-46.0,-22.0],[-47.0,-22.0],[-47.0,-23.0]]]}",
        "estados":"Sao Paulo,Minas Gerais","encerrado":"False","descricao":"$descr","severidade":"$sev",
        "riscos":"['Chuva entre 20 e 30 mm/h.', 'Alagamentos.']","instrucoes":"['Evite abrigar-se.']"$extra}],
        "futuro":[{"id":9,"data_inicio":"2026-12-01T00:00:00.000Z","hora_inicio":"00:00","data_fim":"2026-12-02T00:00:00.000Z","hora_fim":"23:59","poligono":"{}","descricao":"Tempestade","severidade":"Perigo"}]}"""

    @Test fun inmetEventWithNoEnglishNameReadsAsWeatherWarningAndKeepsThePortuguese() {
        val h = InmetBrazil.parse(inmet("Fenomeno Xyzzy", "Perigo"), now).single()
        assertEquals("Severe Weather Warning", h.title)
        assertTrue(h.originalText!!.startsWith("Fenomeno Xyzzy"))
        assertEquals("Portuguese", h.originalLanguage)
    }

    @Test fun inmetAlertsReadIntoTheModelInEnglish() {
        val h = InmetBrazil.parse(inmet("Chuvas Intensas", "Perigo Potencial"), now).single()
        assertEquals("br-inmet:56532", h.id)
        assertEquals("Moderate Heavy Rain Warning", h.title)
        assertEquals(HazardSeverity.MODERATE, h.severity)
        assertEquals(HazardKind.FLOOD, h.kind)
        assertEquals("Sao Paulo; Minas Gerais", h.areaDesc)
        // Always English: one English sentence in the sheet, the Portuguese text kept apart for "Show original (Portuguese)".
        assertEquals("Moderate Heavy Rain Warning for Sao Paulo, Minas Gerais.", h.description)
        assertNull(h.instruction)
        assertEquals("Chuva entre 20 e 30 mm/h. Alagamentos.\n\nEvite abrigar-se.", h.originalText)
        assertEquals("Portuguese", h.originalLanguage)
        assertTrue(HazardPolicy.isShown(h))
        assertTrue(HazardPolicy.coversPoint(h, -22.5, -46.5))
        assertEquals(HazardSeverity.SEVERE, InmetBrazil.parse(inmet("Ventania", "Perigo"), now).single().severity)
        assertEquals(HazardSeverity.EXTREME, InmetBrazil.parse(inmet("Onda de Calor", "Grande Perigo"), now).single().severity)
        assertEquals("Extreme Heat Wave Warning", InmetBrazil.parse(inmet("Onda de Calor", "Grande Perigo"), now).single().title)
        assertTrue(InmetBrazil.parse(inmet("Chuvas Intensas", "Perigo Potencial").replace("\"False\"", "\"True\""), now).isEmpty())
        assertTrue(InmetBrazil.parse(inmet("Chuvas Intensas", "Perigo Potencial"), 1_900_000_000_000L).isEmpty()) // after its end
    }

    @Test fun jmaWidenedCodesKeepAdvisoriesAndTheDefaultStaysFloodOnly() {
        val reports = """[{"controlDatetime":"2026-11-28T01:00:00Z","reportDatetime":"2026-11-28T10:00:00+09:00","warning":{"class10Items":[
            {"areaCode":"130010","kinds":[{"code":"03","status":"X"},{"code":"15","status":"Y"}]}]}}]"""
        val nowMs = java.time.OffsetDateTime.parse("2026-11-28T15:00:00+09:00").toInstant().toEpochMilli()
        assertEquals(listOf("03"), WorldAlertParser.parseJmaActive(reports, nowMs)["130010"])
        val all = WorldAlertParser.parseJmaActive(reports, nowMs, WorldAlertParser.JMA_ALL)
        assertEquals(listOf("03", "15"), all["130010"])
        val areas = """{"features":[{"properties":{"code":"130010","enName":"Test Region"},"geometry":{"type":"MultiPolygon","coordinates":[[[[139.0,35.0],[140.0,35.0],[140.0,36.0],[139.0,35.0]]]]}}]}"""
        val hz = WorldAlertParser.parseJma(all, areas, nowMs, WorldAlertParser.JMA_ALL).sortedBy { it.id }
        assertEquals(listOf("Heavy Rain Warning", "Strong Wind Advisory"), hz.map { it.title })
        assertEquals(HazardKind.WIND, hz[1].kind)
        assertEquals(HazardSeverity.MODERATE, hz[1].severity)
        assertTrue(hz.all { HazardPolicy.isShown(it) })
    }

    @Test fun feedItemsCarryTheirPublicationTime() {
        val rss = """<rss><channel><item><title>A</title><link>https://a.example/1</link><pubDate>Sun, 29 Nov 2026 07:00:00 GMT</pubDate></item>
            <item><title>B</title><link>https://a.example/2</link></item></channel></rss>"""
        val items = WorldAlertParser.parseFeedItems(rss)
        assertEquals(java.time.OffsetDateTime.parse("2026-11-29T07:00:00Z").toInstant().toEpochMilli(), items[0].pubMs)
        assertNull(items[1].pubMs)
        assertEquals(java.time.OffsetDateTime.parse("2026-11-28T17:42:42Z").toInstant().toEpochMilli(), WorldAlertParser.feedTime("2026-11-28T17:42:42-00:00"))
        assertEquals(java.time.OffsetDateTime.parse("2026-11-28T20:20:15Z").toInstant().toEpochMilli(), WorldAlertParser.feedTime("Sat, 28 Nov 2026 17:20:15 -0300"))
        assertNull(WorldAlertParser.feedTime("soon"))
    }

    @Test fun gdacsEventsBecomeCapHazardsOnlyWithAnOutlineAtOrangeOrWorse() {
        val ev = Hazard(
            "GDACS_TC_1001_5", HazardSource.GDACS, HazardKind.CYCLONE, HazardSeverity.SEVERE, "Tropical Cyclone TESTA",
            areaDesc = "Philippines", zoneIds = listOf("https://www.gdacs.org/gdacsapi/api/polygons/getgeometry?x=1"),
        )
        val h = GdacsWorld.fromEvent(ev, square)!!
        assertEquals("gdacs:TC_1001_5", h.id)
        assertEquals(HazardSource.CAP, h.source)
        assertTrue(h.zoneIds.isEmpty())
        assertTrue(HazardPolicy.isShown(h))
        assertTrue(HazardPolicy.coversPoint(h, 45.5, 5.5))
        assertNull(GdacsWorld.fromEvent(ev, emptyList()))
        assertNull(GdacsWorld.fromEvent(ev.copy(severity = HazardSeverity.MINOR), square))
        assertEquals(HazardSource.GDACS, ev.source) // the parser's own list is untouched
    }

    private val sachetCap = """<cap:alert xmlns:cap="urn:oasis:names:tc:emergency:cap:1.2"><cap:identifier>IN-1_43</cap:identifier><cap:status>Actual</cap:status>
        <cap:msgType>Alert</cap:msgType><cap:scope>Public</cap:scope><cap:info><cap:language>en-IN</cap:language><cap:event>Moderate Rain</cap:event>
        <cap:severity>Moderate</cap:severity><cap:expires>2027-06-01T00:00:00+05:30</cap:expires><cap:headline>Rain over a district</cap:headline>
        <cap:parameter><cap:valueName>Polygon URL</cap:valueName><cap:value>https://sachet.example.in/poly?identifier=1</cap:value></cap:parameter>
        <cap:area><cap:areaDesc>A district</cap:areaDesc><cap:geocode><cap:valueName>LGD</cap:valueName><cap:value>575</cap:value></cap:geocode></cap:area></cap:info></cap:alert>"""

    @Test fun anOutlineKeptInASecondFileIsJoinedOnItsOwnHostOnly() {
        assertEquals("https://sachet.example.in/poly?identifier=1", WorldAlertParser.outlineUrl(sachetCap, "https://sachet.example.in/cap?identifier=1"))
        assertNull(WorldAlertParser.outlineUrl(sachetCap, "https://other.example.org/cap")) // another host: not followed
        assertNull(WorldAlertParser.outlineUrl(cap("rain", "Heavy Rain Warning", "Severe"), "https://x/y")) // has its own polygon
        assertTrue(WorldAlertParser.parseCap(sachetCap, "NDMA", "in", now).isEmpty()) // as it comes: no outline, nothing kept
        val joined = WorldAlertParser.withOutline(sachetCap, "<alert><polygon>20.0,70.0 20.0,71.0 21.0,71.0 20.0,70.0</polygon></alert>")
        val h = WorldAlertParser.parseCap(joined, "NDMA", "in", now).single()
        assertEquals("Moderate Rain", h.title)
        assertEquals("A district", h.areaDesc?.substringBefore(';'))
        assertTrue(HazardPolicy.isShown(h))
        assertTrue(HazardPolicy.coversPoint(h, 20.5, 70.8))
        assertEquals(sachetCap, WorldAlertParser.withOutline(sachetCap, "<alert></alert>")) // an empty outline file changes nothing
    }

    private fun cap(event: String, headline: String, severity: String) = """
        <alert xmlns="urn:oasis:names:tc:emergency:cap:1.2"><identifier>nz.1</identifier><status>Actual</status><msgType>Alert</msgType><scope>Public</scope>
        <info><language>en</language><event>$event</event><severity>$severity</severity><expires>2027-06-01T00:00:00+00:00</expires><headline>$headline</headline>
        <area><areaDesc>X</areaDesc><polygon>-42.1,171.3 -42.0,171.5 -41.9,171.4 -42.1,171.3</polygon></area></info></alert>"""

    private fun info(lang: String, event: String, headline: String, desc: String, instr: String, extra: String = "") = """
        <info><language>$lang</language><category>Met</category><event>$event</event><urgency>Expected</urgency><severity>Severe</severity>
        <certainty>Likely</certainty><expires>2027-06-01T00:00:00+00:00</expires><senderName>Test Service</senderName><headline>$headline</headline>
        <description>$desc</description><instruction>$instr</instruction>$extra
        <area><areaDesc>Litoral</areaDesc><polygon>43.2,-4.5 43.3,-4.5 43.3,-4.4 43.2,-4.5</polygon></area></info>"""

    private fun capOf(vararg infos: String) = """<alert xmlns="urn:oasis:names:tc:emergency:cap:1.2"><identifier>t.1</identifier>
        <status>Actual</status><msgType>Alert</msgType><scope>Public</scope>${infos.joinToString("")}</alert>"""

    @Test fun aTwoLanguageCapFileShowsOnlyItsEnglishBlock() {
        val xml = capOf(
            info("es-ES", "Aviso de lluvias de nivel naranja", "Aviso naranja de lluvias", "Lluvias fuertes en el litoral.", "Evite desplazamientos."),
            info("en-GB", "Orange rain warning", "Orange warning of rain", "Heavy rain on the coast.", "Avoid travel."),
        )
        val h = WorldAlertParser.parseCap(xml, "AEMET", "es", now).single()
        assertEquals("Orange rain warning", h.title)
        assertEquals("Orange warning of rain", h.headline)
        assertEquals("Heavy rain on the coast.", h.description)
        assertEquals("Avoid travel.", h.instruction)
        assertNull(h.originalText)
        assertNull(h.originalLanguage)
        // en-US and a bare "en" are English too, whichever comes first.
        assertEquals("Orange rain warning", WorldAlertParser.parseCap(capOf(info("en-US", "Orange rain warning", "h", "d", "i"), info("fr", "Pluie", "h", "d", "i")), "x", "t", now).single().title)
    }

    @Test fun aSpanishOnlyCapFileGetsAnEnglishTitleSummaryAndTheOriginalApart() {
        val xml = capOf(info("es-MX", "Aviso de lluvias", "Lluvias intensas en Chiapas", "Se prevén lluvias fuertes.", "No cruce arroyos."))
        val h = WorldAlertParser.parseCap(xml, "SMN", "mx", now).single()
        assertEquals("Severe Heavy Rain Warning", h.title) // never the Spanish event text
        assertNull(h.headline)
        assertEquals("Severe Heavy Rain Warning for Litoral.", h.description)
        assertNull(h.instruction)
        assertEquals("Lluvias intensas en Chiapas\n\nSe prevén lluvias fuertes.\n\nNo cruce arroyos.", h.originalText)
        assertEquals("Spanish", h.originalLanguage)
        assertEquals(HazardKind.FLOOD, h.kind)
        assertTrue(HazardPolicy.isShown(h))
        // Other event words: Chile's thunderstorms and high temperatures, Panama's high tide, Costa Rica's cold front.
        fun titleOf(event: String) = WorldAlertParser.parseCap(capOf(info("es", event, event, "x", "y")), "x", "t", now).single().title
        assertEquals("Severe Thunderstorm Warning", titleOf("Probables Tormentas Eléctricas en la región"))
        // Mexico's rain notice for a winter storm: the event names the product, the headline is not read.
        val mx = WorldAlertParser.parseCap(capOf(info("es-MX", "Aviso de Lluvias", "1ª Tormenta invernal", "x", "y")), "SMN", "mx", now).single()
        assertEquals("Severe Heavy Rain Warning", mx.title)
        assertEquals("Winter Storm", WorldAlertEnglish.eventName(null, "Primera tormenta invernal"))
        assertEquals("Severe High Temperature Warning", titleOf("Altas Temperaturas en comunas"))
        assertEquals("Severe High Tide Warning", titleOf("Mareas altas en el Pacífico Central"))
        assertEquals("Severe Weather Warning", WorldAlertEnglish.title("Severe", WorldAlertEnglish.eventName(null, "Aviso especial")))
    }

    @Test fun meteoAlarmAwarenessFieldsGiveTheEnglishTitleWhateverTheLanguage() {
        val params = """<parameter><valueName>awareness_level</valueName><value>2; orange; Severe</value></parameter>
            <parameter><valueName>awareness_type</valueName><value>2; snow-ice</value></parameter>"""
        val xml = capOf(info("fr-FR", "Neige-verglas", "Vigilance orange neige-verglas", "Chutes de neige.", "Soyez prudent.", params))
        val h = WorldAlertParser.parseCap(xml, "Meteo-France", "fr", now).single()
        assertEquals("Severe Snow and Ice Warning", h.title)
        assertEquals(HazardKind.WINTER, h.kind)
        assertEquals("French", h.originalLanguage)
        assertEquals("Severe Snow and Ice Warning for Litoral.", h.description)
        assertEquals("Moderate", WorldAlertEnglish.levelWord("Severe", "1; yellow; Moderate")) // the awareness level wins over the CAP severity
        assertEquals("Wind", WorldAlertEnglish.eventName("1; wind", "x"))
        assertEquals("Spanish", WorldAlertEnglish.languageName("es_ES"))
        assertEquals("original language", WorldAlertEnglish.languageName(""))
    }

    @Test fun meteoAlarmServiceTextWithNoEnglishVersionBecomesASummary() {
        val regional = MeteoAlarmVis.parseRegional(regionalJson)!!
        val fr = MeteoAlarmVis.parseDetails(
            """{"warnings":[{"description":{"fr":"Neige 5 a 10 cm."},"instruction":{"fr":"Prudence."},"endDate":"2027-06-01T00:00:00.000000Z","levelId":3,"typeId":2}]}""",
        )
        assertNull(fr.single().description)
        val h = MeteoAlarmVis.build("FR", regional, { square }, { if (it == "f1") fr else emptyList() }, now).first { it.id == "ma-FR:f1:2" }
        assertEquals("Moderate Snow and Ice Warning for Haute-Savoie.", h.description)
        assertEquals("Neige 5 a 10 cm.\n\nPrudence.", h.originalText)
        assertEquals("French", h.originalLanguage)
        assertNull(h.instruction)
    }

    @Test fun registryNamesTheNewCountries() {
        fun ids(lat: Double, lng: Double) = WorldAlertFeeds.covering(listOf(HazardPolicy.Box(lat, lng, lat, lng))).map { it.id }
        assertTrue("ma-fr" in ids(48.85, 2.35))
        assertTrue("ma-it" in ids(41.9, 12.5))
        assertTrue("ma-at" in ids(48.2, 16.4))
        assertTrue("ma-pl" in ids(52.2, 21.0))
        assertTrue("ma-de" in ids(52.5, 13.4))
        assertTrue("ma-es" in ids(40.4, -3.7))
        assertTrue("tw-cwa" in ids(25.03, 121.56))
        assertTrue("br-inmet" in ids(-15.8, -47.9))
        assertTrue("mx-smn" in ids(19.4, -99.1))
        assertTrue("cl-meteo" in ids(-33.45, -70.66))
        assertTrue("co-ideam" in ids(4.7, -74.07))
        assertTrue("in-sachet" in ids(28.6, 77.2))
        assertTrue("pa-imhpa" in ids(8.98, -79.52))
        assertTrue("cr-imn" in ids(9.93, -84.08))
        assertTrue("jo-meteo" in ids(31.95, 35.93))
        assertTrue("gdacs" in ids(14.6, 121.0)) // Manila: the global fallback
        assertFalse("gdacs" in ids(38.55, -121.74))
        assertEquals(WorldFormat.METEOALARM_VIS, WorldAlertFeeds.ALL.first { it.id == "ma-fr" }.format)
        assertEquals("FR", WorldAlertFeeds.ALL.first { it.id == "ma-fr" }.code)
        assertEquals(WorldAlertFeeds.ALL.size, WorldAlertFeeds.ALL.map { it.id }.toSet().size)
        assertTrue(ids(38.55, -121.74).isEmpty()) // Davis: NWS covers it, no national feed does
    }

    // Round 2 (review points of the source readers, 11-29).

    @Test fun anExpiredWindowOfTheSameAreaAndTypeDoesNotHideALiveOne() {
        val regional = MeteoAlarmVis.parseRegional(regionalJson)!!
        val expired = MeteoAlarmVis.parseDetails(detailJson.replace("2027-06-01", "2020-01-01").replace("\"typeId\":2", "\"typeId\":1").replace("\"levelId\":3", "\"levelId\":2"))
        val running = MeteoAlarmVis.parseDetails(detailJson.replace("\"typeId\":2", "\"typeId\":1").replace("\"levelId\":3", "\"levelId\":2").replace("Snow 5-10 cm.", "Gusts to 90 km/h."))
        val hz = MeteoAlarmVis.build("FR", regional, { square }, { if (it == "f1") expired + running else emptyList() }, now)
        val wind = hz.single { it.id == "ma-FR:f1:1" }
        assertEquals("Gusts to 90 km/h.", wind.description)
    }

    @Test fun aCorruptAreaBoxNeverEmptiesOrExplodesTheTileList() {
        val inverted = MeteoAlarmVis.Area("x", 6.0, 46.0, 5.0, 45.0) // west > east and south > north
        assertTrue(MeteoAlarmVis.tilesFor(listOf(inverted)).isNotEmpty())
        val world = MeteoAlarmVis.Area("w", -180.0, -85.0, 180.0, 85.0)
        assertTrue(MeteoAlarmVis.tilesFor(listOf(world)).size <= 256)
    }

    @Test fun cwaBulletinTextTimesAndOutlinesAreReadLeniently() {
        // Two entries for one county merge; a second feature of one county keeps both pieces; a null outline file gives nothing.
        val twice = CwaTaiwan.parseActive("var WarnTown = { '68':{'T':[],'C':['W25-1']}, '68':{'T':[],'C':['W26-1']} };")
        assertEquals(setOf("W25-1", "W26-1"), twice["68"])
        assertTrue(CwaTaiwan.build(mapOf("68" to setOf("W25-1")), emptyMap(), "null", now).isEmpty())
        assertTrue(CwaTaiwan.build(mapOf("68" to setOf("W25-1")), emptyMap(), "<html>", now).isEmpty())
        val js = "var WarnContent = { 'W25':{ 'E':{ 'title':'Strong Wind Advisory', 'issued':'2026-11-29 10:31:00', 'validto':'2026/11/30 23:00:15', " +
            "'content_web':'<p>Line one&nbsp;here</p><br/>Line &amp; two\\r\\nthree' } } };"
        val c = CwaTaiwan.parseContent(js)["W25"]!!
        assertEquals("Line one here\nLine & two\nthree", c.text)
        assertEquals(java.time.OffsetDateTime.parse("2026-11-29T02:31:00Z").toInstant().toEpochMilli(), c.issuedMs)
        assertEquals(java.time.OffsetDateTime.parse("2026-11-30T15:00:00Z").toInstant().toEpochMilli(), c.validToMs)
    }

    @Test fun inmetNamesLevelsHoursAndTheFutureListAreRead() {
        assertEquals("Cold Wave", InmetBrazil.englishName("Onda de Frio"))
        assertEquals("Thunderstorm", InmetBrazil.englishName("Tempestade com Chuva"))
        assertEquals("Wildfire", InmetBrazil.englishName("Incêndio Florestal"))
        assertEquals("Flood", InmetBrazil.englishName("Inundação"))
        assertEquals("Severe Thunderstorm Warning", InmetBrazil.parse(inmet("Tempestade", "Perigo"), now).single().title)
        assertEquals(HazardKind.WINTER, InmetBrazil.parse(inmet("Onda de Frio", "Perigo Potencial"), now).single().kind)
        val poly = """{\"type\":\"Polygon\",\"coordinates\":[[[-47.0,-23.0],[-46.0,-23.0],[-46.0,-22.0],[-47.0,-22.0],[-47.0,-23.0]]]}"""
        val later = """{"hoje":[],"futuro":[{"id":77,"data_inicio":"2026-11-28 00:00:00","hora_inicio":"9:00:00","data_fim":"2026-12-30","hora_fim":"23:59:00","poligono":"$poly","descricao":"Ventania","severidade":"Perigo"}]}"""
        assertEquals("br-inmet:77", InmetBrazil.parse(later, now).single().id)
        // Null lists and entries that are not objects never abort the read.
        assertTrue(InmetBrazil.parse("""{"hoje":null,"futuro":[1,"x"]}""", now).isEmpty())
        assertTrue(InmetBrazil.parse("[]", now).isEmpty())
    }
}
