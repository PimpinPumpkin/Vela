package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The rules that keep "no data" from reading as "safe": partial years, withheld figures, categories a source never records. */
class NoDataIsNotSafeTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val req = SafetyRequest(davis, window)
    private val plain = CityBaseline("Testville", emptyMap())
    private val day = window.end.toEpochDay() - 30

    private fun recs(c: SafetyCategory, n: Int, dayOffset: Long = 30) =
        (0 until n).map { CrimeRecord(davis.lat, davis.lng, c, window.end.toEpochDay() - dayOffset, null, false) }

    @Test fun `a category the source never records is absent from the counts and never raises a notice`() {
        val data = PointData("t", recs(SafetyCategory.ROBBERY, 40), "p", tracked = setOf(SafetyCategory.ROBBERY, SafetyCategory.VIOLENCE))
        val a = SafetyScorer.scorePoints(data, req, plain, null, "x", 1L)
        assertEquals(setOf(SafetyCategory.ROBBERY, SafetyCategory.VIOLENCE), a.counts.keys)
        assertEquals(SafetyCategory.ROBBERY, a.notices.single().category)
    }

    @Test fun `a part year scales the minimum count and a truncated list says at least and draws no trend`() {
        val e = SafetyModel.expected(SafetyCategory.ROBBERY, 1.0, null, 6)
        val n = Math.ceil(e * 5).toInt() + 4
        val six = PointData("t", recs(SafetyCategory.ROBBERY, n), "p", monthsCovered = 6)
        assertEquals(1, SafetyScorer.scorePoints(six, req, plain, null, "x", 1L).notices.size) // 8 reports, minimum 4 for six months
        val cut = PointData("t", recs(SafetyCategory.ROBBERY, 60) + recs(SafetyCategory.ROBBERY, 20, 400), "p", priorYearCovered = true, truncated = true)
        val note = SafetyScorer.scorePoints(cut, req, plain, null, "x", 1L).notices.single()
        assertTrue(note.text, note.text.contains(": at least 60 robberies"))
        assertNull(note.trendPct)
    }

    @Test fun `a larger radius expects proportionally more reports`() {
        val a = SafetyModel.expected(SafetyCategory.VIOLENCE, 1.0, null, 12)
        assertEquals(a * 4, SafetyModel.expected(SafetyCategory.VIOLENCE, 1.0, null, 12, 600), 1e-9)
    }

    @Test fun `the mapper reads a purse snatch robbery as robbery and no weapon as no weapon`() {
        assertEquals(SafetyCategory.ROBBERY, OffenceMapper.map("Robbery - Purse Snatch")!!.category)
        assertFalse(OffenceMapper.map("STRONG ARM - NO WEAPON robbery")!!.weapon)
        assertFalse(OffenceMapper.map("robbery sans arme")!!.weapon)
        assertTrue(OffenceMapper.map("robbery with a knife")!!.weapon)
        assertEquals(SafetyCategory.BIKE_THEFT, OffenceMapper.map("Vol de vélo")!!.category)
        assertEquals(SafetyCategory.ROBBERY, OffenceMapper.map("Vols qualifiés")!!.category)
    }

    @Test fun `a source with no row in the circle is no answer`() = runBlocking {
        val socrata = SocrataSource("t", "T", SafetyFetcher(FakeHttp { ok("[]") }), listOf(SocrataTable("d.example.org", "aaaa-1111", "dt", "latitude", "longitude", "loc", listOf("t"))))
        assertNull(socrata.load(req))
        val layer = ArcGisLayer("https://gis.example.org/FeatureServer/0", "D", listOf("T"))
        assertNull(ArcGisSource("t", "T", SafetyFetcher(FakeHttp { ok("""{"features":[]}""") }), layer).load(req))
        assertNull(ArcGisSource("t", "T", SafetyFetcher(FakeHttp { ok("""{"error":{"code":400}}""") }), layer).cityTotals(window))
    }

    @Test fun `socrata asks for the newest rows first and arcgis pages newest first`() {
        val t = SocrataTable("d.example.org", "aaaa-1111", "dt", "latitude", "longitude", "loc", listOf("t"))
        assertTrue(decoded(SocrataSource("t", "T", SafetyFetcher(FakeHttp { null }), listOf(t)).url(t, req)).contains("\$order=dt DESC"))
        val layer = ArcGisLayer("https://gis.example.org/FeatureServer/0", "D", listOf("T"))
        assertTrue(decoded(ArcGisSource("t", "T", SafetyFetcher(FakeHttp { null }), layer).url(req, 0)).contains("orderByFields=D DESC"))
    }

    @Test fun `a later arcgis page that fails marks the list truncated and drops the trend`() = runBlocking {
        val ms = LocalDate.of(2026, 5, 1).toEpochDay() * 86_400_000L
        val page = """{"features":[{"attributes":{"D":$ms,"T":"Assault"},"geometry":{"x":-121.7405,"y":38.5449}}],"exceededTransferLimit":true}"""
        var n = 0
        val http = FakeHttp { if (n++ == 0) ok(page) else null }
        val d = ArcGisSource("t", "T", SafetyFetcher(http), ArcGisLayer("https://gis.example.org/FeatureServer/0", "D", listOf("T"))).load(req) as PointData
        assertTrue(d.truncated)
        assertFalse(d.priorYearCovered)
        assertEquals(1, d.records.size)
    }

    @Test fun `uk months that fail are no answer and a month of only other offences still counts as published`() = runBlocking {
        fun crime(cat: String, m: String) = """{"category":"$cat","location":{"latitude":"38.5449","longitude":"-121.7405"},"month":"$m"}"""
        val down = FakeHttp { url -> if (url.substringAfter("date=").endsWith("-03") || url.endsWith("-04") || url.endsWith("-05")) null else ok("[" + crime("robbery", "2026-01") + "]") }
        assertNull(UkPoliceSource(SafetyFetcher(down)).load(req))
        val other = FakeHttp { url -> ok("[" + (if (url.endsWith("2026-09")) crime("burglary", "2026-09") else crime("robbery", "2026-01")) + "]") }
        assertEquals(12, (UkPoliceSource(SafetyFetcher(other)).load(req) as PointData).monthsCovered)
    }

    @Test fun `france drops a category when one of its indicators is withheld`() = runBlocking {
        fun row(ind: String, n: String) = """{"indicateur":"$ind","nombre":$n,"insee_pop":50000}"""
        val rows = """{"data":[${row("Violences physiques hors cadre familial", "400")},${row("Vols avec armes", "10")},${row("Vols violents sans arme", "\"ndiff\"")}]}"""
        val http = FakeHttp { url -> if (url.startsWith("https://geo.api.gouv.fr")) ok("""[{"nom":"T","code":"1"}]""") else ok(rows) }
        val d = FranceSource(SafetyFetcher(http)).load(req) as AreaData
        assertEquals(setOf(SafetyCategory.VIOLENCE), d.tracked)
        assertNull(d.counts[SafetyCategory.ROBBERY])
    }
}

class MoreSourcesTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val req = SafetyRequest(davis, window)

    @Test fun `south africa asks the precinct holding the point and sums the categories`() = runBlocking {
        val row = """{"rows":[{"station":"Test Central","pop24":50000.4,"m":10,"aigb":100,"ca":200,"tsc":40,"cr":300,"rac":400,"tmv":50,"tomv":150}]}"""
        val http = FakeHttp { ok(row) }
        val d = SouthAfricaSource(SafetyFetcher(http)).load(req) as AreaData
        val q = decoded(http.urls.single())
        assertTrue(q, q.contains("ST_Point(-121.740500,38.544900)"))
        assertTrue(q, q.contains("from stats_202526 n join stats_202425 g on n.station=g.station")) // the newest year's counts on the outlines that fit
        assertEquals("Test Central", d.areaName)
        assertEquals(AreaUnit.PRECINCT, d.unit)
        assertEquals(350, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(700, d.counts[SafetyCategory.ROBBERY])
        assertEquals(200, d.counts[SafetyCategory.VEHICLE])
        assertEquals(setOf(SafetyCategory.VIOLENCE, SafetyCategory.ROBBERY, SafetyCategory.VEHICLE), d.tracked)
        val a = SafetyScorer.scoreArea(d, davis, "x", 1L)
        val n = a.notices.first { it.category == SafetyCategory.ROBBERY }
        assertTrue(n.text, n.text.contains("in the police precinct of Test Central in 2025/26"))
        assertNull(SouthAfricaSource(SafetyFetcher(FakeHttp { ok("""{"rows":[]}""") })).load(req))
    }

    @Test fun `montreal posts a json sql with a text box and vol categories and parses rows`() = runBlocking {
        val body = """{"success":true,"result":{"records":[{"CATEGORIE":"Vol de véhicule à moteur","DATE":"2026-05-04","LATITUDE":"38.54490","LONGITUDE":"-121.74050"},{"CATEGORIE":"Vols qualifiés","DATE":"2026-05-05","LATITUDE":"38.54490","LONGITUDE":"-121.74050"},{"CATEGORIE":"Vol dans / sur véhicule à moteur","DATE":"2026-05-06","LATITUDE":"","LONGITUDE":""}]}}"""
        val http = FakeHttp { ok(body) }
        val d = MontrealSource(SafetyFetcher(http)).load(req) as PointData
        val sql = http.bodies.single()
        assertTrue(sql, sql.contains("LIKE 'Vol%'"))
        assertTrue(sql, sql.contains("\\\"LATITUDE\\\" >= '38.54"))
        assertTrue(sql, sql.contains("\\\"LONGITUDE\\\" >= '-121.7")) // negative longitudes compare in reverse order as text
        assertEquals(listOf(SafetyCategory.VEHICLE, SafetyCategory.ROBBERY), d.records.map { it.category })
        assertEquals(MontrealSource.TRACKED, d.tracked)
        val totals = MontrealSource(SafetyFetcher(FakeHttp { ok("""{"result":{"records":[{"CATEGORIE":"Vols qualifiés","n":120},{"CATEGORIE":"Vol de véhicule à moteur","n":900}]}}""") })).cityTotals(window)!!
        assertEquals(120, totals[SafetyCategory.ROBBERY])
        assertEquals(900, totals[SafetyCategory.VEHICLE])
        assertNull(MontrealSource(SafetyFetcher(FakeHttp { null })).load(req))
    }

    @Test fun `the new places have a profile and a wired source`() {
        assertEquals("edmonton", SafetyProfiles.at(LatLng(53.54, -113.49))!!.id)
        assertEquals("montreal", SafetyProfiles.at(LatLng(45.55, -73.60))!!.id)
        assertEquals("south-africa", SafetyProfiles.at(LatLng(-26.20, 28.05))!!.id)
        val sources = SafetySources.default(SafetyFetcher(FakeHttp { null }))
        assertNotNull(sources["edmonton"])
        assertEquals(setOf(SafetyCategory.VEHICLE, SafetyCategory.ROBBERY, SafetyCategory.VIOLENCE), (sources["toronto"] as ArcGisSource).let { layerTracked(it) })
    }

    private fun layerTracked(s: ArcGisSource): Set<SafetyCategory> {
        val f = ArcGisSource::class.java.getDeclaredField("layer").apply { isAccessible = true }
        return (f.get(s) as ArcGisLayer).tracked
    }
}

class RepositoryHygieneTest {
    private val gridLondon = LatLng(51.5000, -0.1200)
    private val today = LocalDate.of(2026, 11, 29)

    @Test fun `a city whose totals come back empty has no baseline and nothing is stored for it`() = runBlocking {
        val http = FakeHttp { url -> if (decoded(url).contains("count(*) as n")) ok("[]") else ok("""[{"cmplnt_fr_dt":"2026-03-04T00:00:00.000","ofns_desc":"ROBBERY","pd_desc":"x","latitude":"40.75","longitude":"-73.98"}]""") }
        val store = MemorySafetyStore()
        val r = SafetyRepository(SafetySources.default(SafetyFetcher(http)), store = store, today = { today })
        assertNull(r.assess(LatLng(40.75, -73.98)))
        assertNull(store.get("b:nyc"))
    }

    @Test fun `covers agrees with assess at the edge of a box`() {
        val r = SafetyRepository(SafetySources.default(SafetyFetcher(FakeHttp { null })), today = { today })
        val edge = LatLng(51.2801, -0.12) // just inside the London box's south edge; its cell center is inside too
        assertEquals(SafetyProfiles.at(r.snap(edge)) != null, r.covers(edge))
        assertTrue(r.covers(gridLondon))
    }
}

class ReviewRound2Test {
    private val davis = LatLng(38.5449, -121.7405)
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val req = SafetyRequest(davis, window)

    @Test fun `arcgis pages continue after the rows a short page returned`() = runBlocking {
        val ms = LocalDate.of(2026, 5, 1).toEpochDay() * 86_400_000L
        val page = """{"features":[{"attributes":{"D":$ms,"T":"Assault"},"geometry":{"x":-121.7405,"y":38.5449}},{"attributes":{"D":$ms,"T":"Assault"},"geometry":{"x":-121.7405,"y":38.5449}}],"exceededTransferLimit":true}"""
        val http = FakeHttp { ok(page) }
        ArcGisSource("t", "T", SafetyFetcher(http), ArcGisLayer("https://gis.example.org/FeatureServer/0", "D", listOf("T"))).load(req)
        assertTrue(decoded(http.urls[1]).contains("resultOffset=2&"))
        assertTrue(decoded(http.urls[2]).contains("resultOffset=4&"))
    }

    @Test fun `records that are all outside the circle or the window are no local data`() {
        val far = CrimeRecord(davis.lat + 0.02, davis.lng, SafetyCategory.ROBBERY, window.end.toEpochDay() - 10)
        val stale = CrimeRecord(davis.lat, davis.lng, SafetyCategory.ROBBERY, window.end.toEpochDay() - 900)
        val here = CrimeRecord(davis.lat, davis.lng, SafetyCategory.ROBBERY, window.end.toEpochDay() - 10)
        assertFalse(SafetyScorer.hasLocalData(PointData("t", listOf(far, stale), "p"), req))
        assertTrue(SafetyScorer.hasLocalData(PointData("t", listOf(far, stale, here), "p"), req))
    }

    @Test fun `an exposure count over a bigger circle is not scaled by the area twice`() {
        val base = SafetyModel.expected(SafetyCategory.VIOLENCE, 1.0, 1000.0, 12)
        assertEquals(base * 4, SafetyModel.expected(SafetyCategory.VIOLENCE, 1.0, 4000.0, 12, 600), 1e-9)
    }

    @Test fun `hours outside 0 to 23 are dropped and a nan ratio is no level`() {
        assertNull(clockHour("24:30:00"))
        assertNull(isoHour("2026-05-01T25:10:00"))
        assertEquals(SafetyLevel.NONE, SafetyLevel.forRatio(Double.NaN))
    }

    @Test fun `non violent phrases and unarmed words do not make violence or a weapon`() {
        assertNull(OffenceMapper.map("theft without violence"))
        assertFalse(OffenceMapper.map("robbery without firearm")!!.weapon)
    }

    @Test fun `france reaches the east and the profiles name northern ireland`() {
        assertEquals("france", SafetyProfiles.at(LatLng(49.25, 4.03))!!.id)
        assertEquals("france", SafetyProfiles.at(LatLng(49.12, 6.17))!!.id)
        assertTrue(SafetyProfiles.byId("ewni")!!.cityName.contains("Northern Ireland"))
    }
}
