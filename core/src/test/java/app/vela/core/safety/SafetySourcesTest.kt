package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder
import java.time.LocalDate

/** Scripted transport: answers by URL, records every request. */
internal class FakeHttp(val answer: (String) -> SafetyReply?) : SafetyHttp {
    val urls = java.util.concurrent.CopyOnWriteArrayList<String>()
    val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? {
        urls += url
        if (body != null) bodies += body
        return answer(url)
    }
}

internal fun ok(body: String) = SafetyReply(200, body)

internal fun decoded(url: String): String = URLDecoder.decode(url, "UTF-8")

class UkPoliceSourceTest {
    private val grid = LatLng(51.5000, -0.1200)
    private val req = SafetyRequest(grid, SafetyWindow(LocalDate.of(2026, 11, 29)))

    private fun crime(cat: String, lat: String = "51.50010", lng: String = "-0.12000", month: String = "2026-09") =
        """{"category":"$cat","location_type":"Force","location":{"latitude":"$lat","street":{"id":1,"name":"On or near Test Street"},"longitude":"$lng"},"context":"","month":"$month"}"""

    @Test fun `one request per month for the twelve months ending two months back and the records map to categories`() = runBlocking {
        val http = FakeHttp { url ->
            val m = url.substringAfter("date=")
            ok("[" + listOf(crime("violent-crime", month = m), crime("theft-from-the-person", month = m), crime("burglary", month = m), crime("possession-of-weapons", month = m)).joinToString(",") + "]")
        }
        val d = UkPoliceSource(SafetyFetcher(http)).load(req) as PointData
        assertEquals(13, http.urls.size) // 12 months plus one last-updated
        val crimes = http.urls.filter { it.contains("crimes-street") }
        assertEquals(12, crimes.size)
        assertTrue(crimes.first(), crimes.all { it.contains("poly=") })
        assertTrue(crimes.first(), crimes.first().contains("poly=51.50407,-0.12649"))
        assertEquals(setOf("2026-09", "2025-10"), crimes.map { it.substringAfter("date=") }.let { setOf(it.max(), it.min()) })
        assertEquals(12, d.monthsCovered)
        assertEquals(36, d.records.size) // burglary is not a traveller category
        assertEquals(12, d.records.count { it.category == SafetyCategory.WEAPONS && it.weapon })
        assertEquals("Oct 2025 to Sep 2026", d.periodLabel)
        assertEquals(java.time.YearMonth.of(2025, 10).atDay(1).toEpochDay(), d.currentFromDay)
    }

    @Test fun `an empty newest month is a true zero and a place with no offences at all is no answer`() = runBlocking {
        val http = FakeHttp { url -> if (url.endsWith("date=2026-09")) ok("[]") else ok("[" + crime("robbery") + "]") }
        val d = UkPoliceSource(SafetyFetcher(http)).load(req) as PointData
        assertEquals(12, d.monthsCovered)
        assertEquals("Oct 2025 to Sep 2026", d.periodLabel)
        val none = FakeHttp { ok("[]") }
        assertNull(UkPoliceSource(SafetyFetcher(none)).load(req))
        val down = FakeHttp { null }
        assertNull(UkPoliceSource(SafetyFetcher(down)).load(req))
    }
}

class OpenDataSourcesTest {
    private val center = LatLng(40.7500, -73.9800)
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val req = SafetyRequest(center, window)
    private val nyc = SocrataTable("data.example.org", "abcd-1234", "cmplnt_fr_dt", "latitude", "longitude", "lat_lon", listOf("ofns_desc", "pd_desc"), "cmplnt_fr_tm", 2)

    private fun row(date: String, time: String, off: String, desc: String, lat: String = "40.7500", lng: String = "-73.9800") =
        """{"cmplnt_fr_dt":"${date}T00:00:00.000","cmplnt_fr_tm":"$time","ofns_desc":"$off","pd_desc":"$desc","latitude":"$lat","longitude":"$lng"}"""

    @Test fun `socrata queries a circle over 24 months behind the table lag and parses rows with the separate time column`() = runBlocking {
        val http = FakeHttp { ok("[" + row("2026-03-04", "21:12:00", "ROBBERY", "ROBBERY,OPEN AREA") + "," + row("2026-03-05", "00:00:00", "GRAND LARCENY", "LARCENY,GRAND FROM PERSON,PICKPOCKET") + "," + row("2026-03-06", "10:00:00", "FORGERY", "FORGERY") + "]") }
        val src = SocrataSource("t", "Test", SafetyFetcher(http), listOf(nyc))
        val d = src.load(req) as PointData
        val q = decoded(http.urls.single())
        assertTrue(q, q.contains("within_circle(lat_lon,40.750000,-73.980000,300)"))
        assertTrue(q, q.contains("cmplnt_fr_dt >= '2024-09-29T00:00:00'")) // 24 months back, then the 2-month lag
        assertTrue(q, q.contains("cmplnt_fr_dt <= '2026-09-29T23:59:59'"))
        assertTrue(q, q.contains("\$limit=50000"))
        assertEquals(2, d.records.size)
        assertEquals(SafetyCategory.ROBBERY, d.records[0].category)
        assertEquals(21, d.records[0].hour)
        assertNull(d.records[1].hour) // 00:00:00 is a date-only placeholder
        assertTrue(d.priorYearCovered)
        assertEquals("Oct 2025 to Sep 2026", d.periodLabel)
        assertEquals(LocalDate.of(2025, 9, 29).toEpochDay(), d.currentFromDay)
    }

    @Test fun `a table without a point column uses a text box with negative ranges reversed`() = runBlocking {
        val seattleLike = SocrataTable("data.example.org", "wxyz-9876", "offense_date", "latitude", "longitude", null, listOf("offense_sub_category"))
        val http = FakeHttp { ok("[]") }
        SocrataSource("t", "Test", SafetyFetcher(http), listOf(seattleLike)).load(SafetyRequest(LatLng(47.6097, -122.3331), window))
        val q = decoded(http.urls.single())
        assertTrue(q, q.contains("latitude >= '47.606"))
        assertTrue(q, q.contains("longitude >= '-122.329") && q.contains("longitude <= '-122.337"))
    }

    @Test fun `a full page marks the data truncated and a failed table is no answer`() = runBlocking {
        val rows = (0 until SocrataSource.LIMIT).joinToString(",", "[", "]") { """{"cmplnt_fr_dt":"2026-03-04T00:00:00.000","ofns_desc":"ROBBERY","latitude":"40.75","longitude":"-73.98"}""" }
        val http = FakeHttp { ok(rows) }
        val one = SocrataTable("d.example.org", "aaaa-1111", "cmplnt_fr_dt", "latitude", "longitude", "lat_lon", listOf("ofns_desc"))
        assertTrue((SocrataSource("t", "T", SafetyFetcher(http), listOf(one)).load(req) as PointData).truncated)
        val two = FakeHttp { url -> if (url.contains("aaaa-1111")) null else ok("[]") }
        val both = SocrataSource("t", "T", SafetyFetcher(two), listOf(one, SocrataTable("d.example.org", "bbbb-2222", "cmplnt_fr_dt", "latitude", "longitude", "lat_lon", listOf("ofns_desc"))))
        assertNull(both.load(req)) // one table missing would score a part-year
        assertEquals(1, two.urls.size)
        assertNull(SocrataSource("t", "T", SafetyFetcher(FakeHttp { null }), listOf(one)).load(req))
    }

    @Test fun `city totals group by the label columns and sum the mapped categories`() = runBlocking {
        val http = FakeHttp { ok("""[{"ofns_desc":"ROBBERY","pd_desc":"ROBBERY,OPEN AREA","n":"120"},{"ofns_desc":"ROBBERY","pd_desc":"ROBBERY,COMMERCIAL","n":"30"},{"ofns_desc":"FORGERY","pd_desc":"x","n":"9"},{"ofns_desc":"FELONY ASSAULT","pd_desc":"ASSAULT 2","n":"500"}]""") }
        val t = SocrataSource("t", "T", SafetyFetcher(http), listOf(nyc)).cityTotals(window)!!
        assertEquals(150, t[SafetyCategory.ROBBERY])
        assertEquals(500, t[SafetyCategory.VIOLENCE])
        assertNull(t[SafetyCategory.VEHICLE])
        val q = decoded(http.urls.single())
        assertTrue(q, q.contains("\$group=ofns_desc,pd_desc"))
        assertTrue(q, q.contains("count(*) as n"))
    }

    private val layer = ArcGisLayer("https://gis.example.org/FeatureServer/0", "OCC_DATE", listOf("OFFENCE", "CSI_CATEGORY"), "OCC_HOUR", "X > 0")

    private fun feature(ms: Long, offence: String, hour: String = "17") =
        """{"attributes":{"OCC_DATE":$ms,"OFFENCE":"$offence","CSI_CATEGORY":"$offence","OCC_HOUR":"$hour"},"geometry":{"x":-73.98,"y":40.75}}"""

    @Test fun `arcgis asks for a point and distance with the filter and parses attributes and geometry`() = runBlocking {
        val ms = LocalDate.of(2026, 5, 1).toEpochDay() * 86_400_000L
        val http = FakeHttp { ok("""{"features":[${feature(ms, "Assault")},${feature(ms, "Auto Theft", "3")},${feature(ms, "Mischief")}],"exceededTransferLimit":false}""") }
        val d = ArcGisSource("t", "T", SafetyFetcher(http), layer).load(req) as PointData
        val q = decoded(http.urls.single())
        assertTrue(q, q.contains("geometry=-73.980000,40.750000"))
        assertTrue(q, q.contains("distance=300&units=esriSRUnit_Meter"))
        assertTrue(q, q.contains("outSR=4326"))
        assertTrue(q, q.contains("AND (X > 0)"))
        assertEquals(listOf(SafetyCategory.VIOLENCE, SafetyCategory.VEHICLE), d.records.map { it.category })
        assertEquals(listOf(17, 3), d.records.map { it.hour })
        assertEquals(ms / 86_400_000L, d.records[0].epochDay)
    }

    @Test fun `arcgis pages while the layer says the transfer limit was exceeded and stops at the page cap`() = runBlocking {
        val ms = LocalDate.of(2026, 5, 1).toEpochDay() * 86_400_000L
        val http = FakeHttp { """{"features":[${feature(ms, "Assault")}],"exceededTransferLimit":true}""".let(::ok) }
        val d = ArcGisSource("t", "T", SafetyFetcher(http), layer).load(req) as PointData
        assertEquals(ArcGisSource.MAX_PAGES, http.urls.size)
        assertTrue(decoded(http.urls[1]).contains("resultOffset=1&"))
        assertTrue(d.truncated)
        assertEquals(ArcGisSource.MAX_PAGES, d.records.size)
    }

    @Test fun `arcgis city totals use grouped statistics`() = runBlocking {
        val http = FakeHttp { ok("""{"features":[{"attributes":{"OFFENCE":"Robbery - Mugging","CSI_CATEGORY":"Robbery","n":70}},{"attributes":{"OFFENCE":"Assault","CSI_CATEGORY":"Assault","n":400}}]}""") }
        val t = ArcGisSource("t", "T", SafetyFetcher(http), layer).cityTotals(window)!!
        assertEquals(70, t[SafetyCategory.ROBBERY])
        assertEquals(400, t[SafetyCategory.VIOLENCE])
        assertTrue(decoded(http.urls.single()).contains("groupByFieldsForStatistics=OFFENCE,CSI_CATEGORY"))
    }
}

class SafetyExtrasTest {
    @Test fun `overpass counts come back as pois buildings stops in query order`() {
        val body = """{"elements":[{"type":"count","id":0,"tags":{"nodes":"664","ways":"0","relations":"0","total":"664"}},{"type":"count","id":0,"tags":{"nodes":"0","ways":"836","relations":"0","total":"836"}},{"type":"count","id":0,"tags":{"nodes":"4","ways":"0","relations":"0","total":"4"}}]}"""
        val e = OverpassExposure(SafetyFetcher(FakeHttp { null })).parse(body)!!
        assertEquals(664, e.pois)
        assertEquals(836, e.buildings)
        assertEquals(4, e.stops)
        assertNull(OverpassExposure(SafetyFetcher(FakeHttp { null })).parse("""{"elements":[]}"""))
        assertNull(OverpassExposure(SafetyFetcher(FakeHttp { null })).parse("<html>busy</html>"))
    }

    @Test fun `overpass tries the next mirror once and then gives up`() = runBlocking {
        val good = """{"elements":[{"type":"count","tags":{"total":"1"}},{"type":"count","tags":{"total":"2"}},{"type":"count","tags":{"total":"3"}}]}"""
        val http = FakeHttp { url -> if (url.startsWith("https://a.example")) null else ok(good) }
        val ex = OverpassExposure(SafetyFetcher(http), { listOf("https://a.example/i", "https://b.example/i", "https://c.example/i") }, maxAttempts = 2)
        assertEquals(3, ex.at(38.5, -121.7, 300)!!.stops)
        assertEquals(2, http.urls.size)
        val dead = FakeHttp { null }
        assertNull(OverpassExposure(SafetyFetcher(dead), { listOf("https://a.example/i", "https://b.example/i", "https://c.example/i") }).at(38.5, -121.7, 300))
        assertEquals(2, dead.urls.size)
    }

    @Test fun `cityalert keeps exact police points that map to a category and drops press items and calls for service`() {
        val body = """{"incidents":[
            {"source":"city-police","type":"robbery","title":"Robbery - 100 BLOCK TEST ST","lat":38.5449,"lon":-121.7405,"time":"2026-11-28T10:00:00Z","approximate":false},
            {"source":"city-police","type":"assault","title":"Assault","lat":38.5460,"lon":-121.7405,"time":"2026-11-29T01:00:00Z"},
            {"source":"town-media","type":"violent crime","title":"Press item","lat":38.5449,"lon":-121.7405,"time":"2026-11-28T10:00:00Z"},
            {"source":"press","type":"crime","title":"Shooting reported","lat":38.5449,"lon":-121.7405,"time":"2026-11-28T10:00:00Z","approximate":true},
            {"source":"city-cfs","type":"traffic stop","title":"Traffic stop","lat":38.5449,"lon":-121.7405,"time":"2026-11-28T10:00:00Z"},
            {"source":"city-police","type":"robbery","title":"Far away","lat":38.60,"lon":-121.7405,"time":"2026-11-28T10:00:00Z"}]}"""
        val list = CityAlertSource(SafetyFetcher(FakeHttp { null })).parse(body, 38.5449, -121.7405, 1000)!!
        assertEquals(listOf("Assault", "Robbery - 100 BLOCK TEST ST"), list.map { it.title }) // newest first
        assertTrue(list[0].distanceM in 100..140)
        assertTrue(CityAlertSource(SafetyFetcher(FakeHttp { null })).url(38.5449, -121.7405, 1000).contains("days=7&limit=300&bbox=-121.75"))
    }

    @Test fun `the fetcher backs a refusing host off without touching the network`() = runBlocking {
        var now = 0L
        val http = FakeHttp { SafetyReply(429, null) }
        val f = SafetyFetcher(http, { now }, backoffBaseMs = 60_000)
        // A single refusal never quiets the host: backoff needs 3 consecutive failures.
        assertNull(f.get("https://h.example/a"))
        assertEquals(false, f.backingOff("https://h.example/a"))
        assertNull(f.get("https://h.example/b"))
        assertEquals(2, http.urls.size)
        assertEquals(false, f.backingOff("https://h.example/b"))
        // The third consecutive failure trips the backoff.
        assertNull(f.get("https://h.example/c"))
        assertEquals(3, http.urls.size)
        assertEquals(true, f.backingOff("https://h.example/d"))
        // While backing off the fetcher answers without touching the network.
        val reqBefore = f.requests
        assertNull(f.get("https://h.example/d"))
        assertEquals(3, http.urls.size)
        assertEquals(reqBefore, f.requests)
        // After the window the host is tried again.
        now = 61_000
        assertNull(f.get("https://h.example/e"))
        assertEquals(4, http.urls.size)
        // A 2xx resets the consecutive count: two more refusals still leave the host live.
        var serveOk = false
        val http2 = FakeHttp { if (serveOk) ok("{}") else SafetyReply(429, null) }
        val g = SafetyFetcher(http2, { now }, backoffBaseMs = 60_000)
        assertNull(g.get("https://h.example/a"))
        assertNull(g.get("https://h.example/b"))
        serveOk = true
        assertEquals("{}", g.get("https://h.example/c"))
        serveOk = false
        assertNull(g.get("https://h.example/d"))
        assertNull(g.get("https://h.example/e"))
        assertEquals(false, g.backingOff("https://h.example/f"))
        assertEquals(5, http2.urls.size)
    }
}

class FranceSourceTest {
    private val req = SafetyRequest(LatLng(48.0, 2.0), SafetyWindow(LocalDate.of(2026, 11, 29)))
    private val geo = """[{"nom":"Testville","code":"99999","population":50000}]"""

    private fun row(ind: String, n: String, pop: Int = 50_000) =
        """{"CODGEO_2026":"99999","annee":2025,"indicateur":"$ind","unite_de_compte":"Victime","nombre":$n,"insee_pop":$pop}"""

    private val rows = """{"data":[${row("Violences physiques hors cadre familial", "400")},${row("Vols avec armes", "10")},${row("Vols violents sans arme", "100")},
        ${row("Vols sans violence contre des personnes", "null")},${row("Vols de v\u00e9hicule", "60")},${row("Vols dans les v\u00e9hicules", "200")},${row("Vols d'accessoires sur v\u00e9hicules", "0")},${row("Cambriolages de logement", "300")}]}"""

    @Test fun `commune counts sum the indicators of a category and skip withheld figures`() = runBlocking {
        val http = FakeHttp { url -> if (url.startsWith("https://geo.api.gouv.fr")) ok(geo) else ok(rows) }
        val d = FranceSource(SafetyFetcher(http)).load(req) as AreaData
        assertEquals(2, http.urls.size)
        assertTrue(http.urls[0].contains("lat=48.00000&lon=2.00000"))
        assertTrue(http.urls[1].contains("CODGEO_2026__exact=99999&annee__exact=2025&page_size=50"))
        assertEquals("Testville", d.areaName)
        assertEquals(AreaUnit.COMMUNE, d.unit)
        assertEquals(50_000, d.residents)
        assertEquals(400, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(110, d.counts[SafetyCategory.ROBBERY])
        assertEquals(260, d.counts[SafetyCategory.VEHICLE])
        assertNull(d.counts[SafetyCategory.THEFT_PERSON])
        assertEquals("2025", d.period)
        val a = SafetyScorer.scoreArea(d, req.center, "x", 1L)
        val v = a.notices.first { it.category == SafetyCategory.VIOLENCE }
        assertEquals(SafetyLevel.HIGHER, v.level) // 400 against 3.156 per 1,000 of 50,000 = 158 expected, 2.5x
        assertTrue(v.text, v.text.contains("in the commune of Testville in 2025"))
    }

    @Test fun `a year with no rows falls back one year and a place outside France is no answer`() = runBlocking {
        val http = FakeHttp { url -> if (url.startsWith("https://geo.api.gouv.fr")) ok(geo) else if (url.contains("annee__exact=2025")) ok("""{"data":[]}""") else ok(rows.replace("2025", "2024")) }
        val d = FranceSource(SafetyFetcher(http)).load(req) as AreaData
        assertEquals(3, http.urls.size)
        assertEquals("2024", d.period)
        val abroad = FakeHttp { ok("[]") }
        assertNull(FranceSource(SafetyFetcher(abroad)).load(req))
        assertEquals(1, abroad.urls.size)
    }

    @Test fun `the repository serves a french place as one area answer`() = runBlocking {
        val http = FakeHttp { url -> if (url.startsWith("https://geo.api.gouv.fr")) ok(geo) else ok(rows) }
        val r = SafetyRepository(SafetySources.default(SafetyFetcher(http)), today = { LocalDate.of(2026, 11, 29) })
        val a = r.assess(LatLng(47.0, 2.0))!!
        assertEquals("fr-ssmsi", a.sourceId)
        assertEquals("in the commune", a.unitPhrase)
        assertEquals(400, a.counts.getValue(SafetyCategory.VIOLENCE))
        assertNotNull(r.cached(LatLng(47.0, 2.0)))
        assertEquals(2, http.urls.size)
    }
}
