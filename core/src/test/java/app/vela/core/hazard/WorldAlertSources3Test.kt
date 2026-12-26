package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime

class WorldAlertSources3Test {
    private val now = OffsetDateTime.parse("2026-11-29T10:00:00+02:00").toInstant().toEpochMilli()

    private val saws = """[
      {"warningID":648272,"identifier":"abc","status":"Actual","msgType":"Update","scope":"Restricted","senderName":"SAWS Regional Office",
       "eevent":"Veld Fire Conditions","severity":"Extreme","urgency":"Future","certainty":"Likely","startTime":"2026-11-29T08:00:00",
       "expires":"2026-11-29T19:59:59","headline":"Veld Fire Conditions","areaDesc":"Test Municipality","description":"FDI above 75.",
       "instruction":"Stand by.","polygon":"-28.4,20.0 -27.7,20.0 -27.8,20.4 -28.4,20.0","sent":"2026-11-28T09:42:43"},
      {"warningID":2,"status":"Actual","msgType":"Update","eevent":"Old","severity":"Severe","expires":"2026-11-28T10:00:00","polygon":"-28.4,20.0 -27.7,20.0 -27.8,20.4 -28.4,20.0"},
      {"warningID":3,"status":"Actual","msgType":"Update","eevent":"No outline","severity":"Severe","expires":"2026-11-30T10:00:00","polygon":null},
      {"warningID":4,"status":"Actual","msgType":"Cancel","eevent":"Cancelled","severity":"Severe","expires":"2026-11-30T10:00:00","polygon":"-28.4,20.0 -27.7,20.0 -27.8,20.4 -28.4,20.0"}
    ]"""

    @Test fun sawsKeepsLiveWarningsWithAnOutline() {
        val hz = SawsSouthAfrica.parse(saws, now)
        assertEquals(1, hz.size)
        val h = hz[0]
        assertEquals("za-saws:648272", h.id)
        assertEquals("Veld Fire Conditions", h.title)
        assertEquals(HazardSeverity.EXTREME, h.severity)
        assertEquals(1, h.polygons.size)
        assertEquals(4, h.polygons[0][0].size)
        // 19:59:59 South African time is 17:59:59 UTC.
        assertEquals(OffsetDateTime.parse("2026-11-29T19:59:59+02:00").toInstant().toEpochMilli(), h.expiresMs)
        assertTrue(WorldAlertRules.isShown(h))
    }

    @Test fun sawsBadTextGivesNothing() {
        assertTrue(SawsSouthAfrica.parse("<html>", now).isEmpty())
        assertTrue(SawsSouthAfrica.parse("{}", now).isEmpty())
    }

    private val bmkg = """{"type":"FeatureCollection","features":[
      {"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[105.25,-5.40,0],[105.26,-5.40,0],[105.26,-5.42,0],[105.25,-5.40,0]]]},
       "properties":{"idlaporan":"R1","namakecamatan":"A","namakotakab":"Kota X","namaprovinsi":"LAMPUNG",
       "kategoridampak":"['HujanSedang-Lebat', 'Kilat/Petir', 'AnginKencang']","waktuberlaku":1795945980000,"waktuberakhir":1795955400000}},
      {"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[105.30,-5.40,0],[105.31,-5.40,0],[105.31,-5.42,0],[105.30,-5.40,0]]]},
       "properties":{"idlaporan":"R1","namakecamatan":"B","namakotakab":"Kota X","namaprovinsi":"LAMPUNG",
       "kategoridampak":"['HujanSedang-Lebat', 'Kilat/Petir', 'AnginKencang']","waktuberlaku":1795945980000,"waktuberakhir":1795955400000}},
      {"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[110.0,-5.0],[110.1,-5.0],[110.1,-5.1],[110.0,-5.0]]]},
       "properties":{"idlaporan":"R2","namakecamatan":"C","namakotakab":"Kab Y","namaprovinsi":"JAWA TENGAH","kategoridampak":"['AnginKencang']","waktuberakhir":1000}}
    ]}"""

    @Test fun bmkgMergesSubDistrictsOfOneReportAndNamesItInEnglish() {
        val nowBmkg = 1795950000000L
        val hz = BmkgIndonesia.parse(bmkg, nowBmkg)
        assertEquals(1, hz.size) // R2 ended long ago
        val h = hz[0]
        assertEquals("id-bmkg:R1", h.id)
        assertEquals("Moderate to Heavy Rain, Lightning and Strong Wind Warning", h.title)
        assertEquals(2, h.polygons.size)
        assertEquals(HazardKind.FLOOD, h.kind) // a rain product draws the flood waves
        assertEquals("Indonesian", h.originalLanguage)
        assertNotNull(h.originalText)
        assertTrue(h.description.startsWith("Moderate to Heavy Rain"))
        assertTrue(WorldAlertRules.isShown(h))
    }

    @Test fun bmkgQueryCarriesTheViewEnvelope() {
        val u = BmkgIndonesia.url(HazardPolicy.Box(-6.0, 106.0, -5.0, 107.0))
        assertTrue(u.contains("geometry=106.0000%2C-6.0000%2C107.0000%2C-5.0000"))
        assertTrue(u.contains("tipearea%3D%27Area+Terjadi%27"))
        assertFalse(BmkgIndonesia.url(null).contains("geometry="))
        assertEquals(listOf("Strong Wind"), BmkgIndonesia.categories("['AnginKencang']"))
    }

    @Test fun newAdaptersCoverTheirCountriesOnly() {
        fun ids(lat: Double, lng: Double) =
            WorldAlertFeeds.covering(listOf(HazardPolicy.Box(lat, lng, lat, lng))).map { it.id }
        assertTrue("za-saws" in ids(-26.2, 28.0)) // Johannesburg
        assertTrue("id-bmkg" in ids(-6.2, 106.8)) // Jakarta
        assertTrue("th-tmd" in ids(13.75, 100.5)) // Bangkok
        assertTrue("sa-ncm" in ids(24.7, 46.7)) // Riyadh
        assertTrue("lk-meteo" in ids(6.93, 79.85)) // Colombo
        assertFalse("za-saws" in ids(38.54, -121.74)) // Davis
    }

    private val arPage = """<html><body><h1>SMN</h1>
<div class="item">
<div class="titulo">
Tormentas</div>
<div class="fecha">
Sun, 29 Nov 2026 12:00:01 GMT</div>
<div class="descripcion">
Tormentas aisladas.</div>
<div class="link">
<a href="https://ssl.smn.gob.ar/feeds/CAP/xml_generados/CAP_1.xml" target="_blank">Ver XML CAP</a>
</div>
</div>
<div class="item"><div class="titulo">Viento</div><div class="fecha">Sun, 29 Nov 2026 11:00:01 GMT</div><div class="descripcion">x</div>
<a href="https://ssl.smn.gob.ar/feeds/CAP/xml_generados/CAP_2.xml">Ver</a></div></body></html>"""

    private val arCap = """<?xml version="1.0"?><alert xmlns="urn:oasis:names:tc:emergency:cap:1.2"><identifier>urn:oid:2.49.0.1.32.0.1</identifier>
<sender>smn@smn.gob.ar</sender><sent>2026-11-29T08:46:40-03:00</sent><status>Actual</status><msgType>Update</msgType><scope>Public</scope>
<info><language>es-AR</language><category>Met</category><event>Tormentas</event><urgency>Future</urgency><severity>Moderate</severity>
<certainty>Likely</certainty><expires>2099-12-01T02:59:59-03:00</expires><senderName>SMN</senderName><headline>Tormentas</headline>
<description>Tormentas aisladas.</description><area><areaDesc></areaDesc>
<polygon>-35.92,-63.38 -35.92,-63.94 -35.82,-63.94 -35.8,-65.1 -35,-63.38 -35.92,-63.38</polygon></area></info></alert>"""

    @Test fun bmkgCategoryWithNoEnglishNameReadsAsWeatherWarningAndKeepsTheIndonesian() {
        val one = """{"type":"FeatureCollection","features":[
          {"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[105.25,-5.40],[105.26,-5.40],[105.26,-5.42],[105.25,-5.40]]]},
           "properties":{"idlaporan":"R5","namakecamatan":"A","kategoridampak":"['BanjirBandang']","waktuberlaku":1795940000000,"waktuberakhir":1795951000000}}]}"""
        val h = BmkgIndonesia.parse(one, 1795950000000L).single()
        assertEquals("Moderate Weather Warning", h.title)
        assertTrue(h.originalText!!.contains("BanjirBandang"))
        assertEquals("Indonesian", h.originalLanguage)
    }

    @Test fun bmkgUnionsCategoriesAndWidensTheWindow() {
        val two = """{"type":"FeatureCollection","features":[
          {"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[105.25,-5.40],[105.26,-5.40],[105.26,-5.42],[105.25,-5.40]]]},
           "properties":{"idlaporan":"R9","namakecamatan":"A","kategoridampak":"['HujanSedang-Lebat']","waktuberlaku":1795940000000,"waktuberakhir":1795951000000}},
          {"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[105.30,-5.40],[105.31,-5.40],[105.31,-5.42],[105.30,-5.40]]]},
           "properties":{"idlaporan":"R9","namakecamatan":"B","kategoridampak":"['Kilat/Petir']","waktuberlaku":1795930000000,"waktuberakhir":1795959000000}}]}"""
        val h = BmkgIndonesia.parse(two, 1795950000000L).single()
        assertEquals("id-bmkg:R9", h.id)
        assertEquals("Moderate to Heavy Rain and Lightning Warning", h.title)
        assertEquals(1795930000000L, h.issuedMs)
        assertEquals(1795959000000L, h.expiresMs)
    }

    @Test fun smnEntitiesAreDecoded() {
        assertEquals("áé & ñ", WorldAlertParser.unesc("&aacute;&eacute; &amp; &#241;"))
        val page = """<div class="item"><div class="titulo">Tormentas con &aacute; &amp; granizo</div><div class="fecha">Sun, 29 Nov 2026 12:00:01 GMT</div><div class="descripcion">x</div><a href="https://ssl.smn.gob.ar/feeds/CAP/xml_generados/CAP_9.xml">Ver</a></div>"""
        assertEquals("Tormentas con á & granizo", WorldAlertParser.parseFeedItems(page).single().title)
    }

    @Test fun argentinaPageListsItsCapFilesAndReadsAsEnglish() {
        val items = WorldAlertParser.parseFeedItems(arPage)
        assertEquals(2, items.size)
        assertEquals("https://ssl.smn.gob.ar/feeds/CAP/xml_generados/CAP_1.xml", items[0].link)
        assertEquals("Tormentas", items[0].title)
        assertNotNull(items[0].pubMs)
        val hz = WorldAlertParser.parseCap(arCap, "SMN", "ar-smn", now)
        assertEquals(1, hz.size)
        assertEquals("Moderate Thunderstorm Warning", hz[0].title)
        assertEquals("Spanish", hz[0].originalLanguage)
        assertEquals(1, hz[0].polygons.size)
    }
}
