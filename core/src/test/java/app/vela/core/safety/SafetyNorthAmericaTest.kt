package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * North America sources: each saved real reply (core/src/test/resources/safety/na_*.json, trimmed
 * only to stay small; values untouched) parses to the expected counts and categories, a malformed
 * reply gives no data without throwing, and the profile box holds a known point of the city but not
 * a point ~200 km away. Expected numbers were read off the live replies on 2026-11-30.
 *
 * ArcGIS fakes answer only the first page: a real second page holds different rows, never the same
 * reply again.
 */
class SafetyNorthAmericaTest {
    private fun res(name: String): String =
        (javaClass.getResourceAsStream("/safety/$name") ?: error("missing fixture $name")).readBytes().decodeToString()

    private fun req(lat: Double, lng: Double, end: LocalDate = LocalDate.of(2026, 11, 30)) =
        SafetyRequest(LatLng(lat, lng), SafetyWindow(end))

    private fun socrata(id: String, t: SocrataTable) = SocrataSource(id, "Test", SafetyFetcher(FakeHttp { ok(res("na_$id.json")) }), listOf(t))

    private fun firstPage(fixture: String): FakeHttp = FakeHttp { url ->
        if (decoded(url).contains("resultOffset=0")) ok(res(fixture)) else ok("""{"features":[]}""")
    }

    private fun arcgis(id: String, layer: ArcGisLayer, fixture: String = "na_$id.json") =
        ArcGisSource(id, "Test", SafetyFetcher(firstPage(fixture)), layer)

    private fun counts(d: PointData): Map<SafetyCategory, Int> =
        d.records.groupingBy { it.category }.eachCount()

    // ---------- Socrata point sources ----------

    @Test fun `lapd parses nibrs rows with numeric coordinates`() = runBlocking {
        val d = socrata("lapd", NorthAmericaTables.lapd()).load(req(34.0522, -118.2437)) as PointData
        assertEquals(85, d.records.size)
        assertEquals(44, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(31, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(6, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(4, counts(d)[SafetyCategory.THEFT_PERSON])
        assertTrue(d.records.all { it.lat in 34.0..34.2 && it.lng in -118.5..-118.1 })
    }

    @Test fun `dallas parses the point column with its own time column`() = runBlocking {
        val d = socrata("dallas", NorthAmericaTables.dallas()).load(req(32.7767, -96.7970)) as PointData
        assertEquals(46, d.records.size)
        assertEquals(26, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(18, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(2, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `kcmo parses the 2026 table`() = runBlocking {
        val d = socrata("kcmo", NorthAmericaTables.kcmo()).load(req(39.0997, -94.5786)) as PointData
        assertEquals(108, d.records.size)
        assertEquals(71, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(33, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(4, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `cincinnati parses numeric coordinates`() = runBlocking {
        val d = socrata("cincy", NorthAmericaTables.cincinnati()).load(req(39.1031, -84.5120)) as PointData
        assertEquals(99, d.records.size)
        assertEquals(90, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(7, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(2, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `baton rouge parses the point column`() = runBlocking {
        val d = socrata("brla", NorthAmericaTables.batonRouge()).load(req(30.4515, -91.1871)) as PointData
        assertEquals(54, d.records.size)
        assertEquals(24, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(25, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(3, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
    }

    // ---------- ArcGIS point sources ----------

    @Test fun `ottawa parses ytd offences with hhmm hours`() = runBlocking {
        val d = arcgis("ottawa", NorthAmericaLayers.ottawa()).load(req(45.4215, -75.6972)) as PointData
        assertEquals(15, d.records.size)
        assertEquals(11, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(3, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(1, counts(d)[SafetyCategory.VEHICLE])
        assertTrue(d.records.all { it.hour == null || it.hour in 0..23 })
    }

    @Test fun `york parses string dates with clock hours`() = runBlocking {
        val d = arcgis("york", NorthAmericaLayers.york()).load(req(43.8561, -79.3370)) as PointData
        assertEquals(17, d.records.size)
        assertEquals(10, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(5, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(2, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `windsor parses plain categories`() = runBlocking {
        val d = arcgis("windsor", NorthAmericaLayers.windsor()).load(req(42.3149, -83.0364)) as PointData
        assertEquals(17, d.records.size)
        assertEquals(14, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
        assertEquals(1, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `minneapolis parses abbreviated offence codes`() = runBlocking {
        val d = arcgis("mpls", NorthAmericaLayers.minneapolis()).load(req(44.9778, -93.2650)) as PointData
        assertEquals(60, d.records.size)
        assertEquals(41, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(11, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(4, counts(d)[SafetyCategory.BIKE_THEFT])
        assertEquals(3, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(1, counts(d)[SafetyCategory.THEFT_PERSON])
    }

    @Test fun `detroit parses rms categories`() = runBlocking {
        val d = arcgis("detroit", NorthAmericaLayers.detroit()).load(req(42.3314, -83.0458)) as PointData
        assertEquals(26, d.records.size)
        assertEquals(19, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(4, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
        assertEquals(1, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `charlotte parses nibrs codes`() = runBlocking {
        val d = arcgis("charlotte", NorthAmericaLayers.charlotte()).load(req(35.2271, -80.8431)) as PointData
        assertEquals(11, d.records.size)
        assertEquals(6, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(5, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `las vegas parses nibrs offences`() = runBlocking {
        val d = arcgis("lvmpd", NorthAmericaLayers.lasVegas()).load(req(36.1699, -115.1398)) as PointData
        assertEquals(13, d.records.size)
        assertEquals(9, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(2, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `halton parses the third-party crime map`() = runBlocking {
        val d = arcgis("halton", NorthAmericaLayers.halton()).load(req(43.4474, -79.6838)) as PointData
        assertEquals(22, d.records.size)
        assertEquals(19, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(2, counts(d)[SafetyCategory.BIKE_THEFT])
        assertEquals(1, counts(d)[SafetyCategory.ROBBERY])
    }

    @Test fun `philadelphia parses part 1 and 2 incidents`() = runBlocking {
        val d = arcgis("philly", NorthAmericaLayers.philadelphia()).load(req(39.9526, -75.1652)) as PointData
        assertEquals(56, d.records.size)
        assertEquals(40, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(10, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(4, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
    }

    @Test fun `sacramento excludes hidden domestic-violence rows`() = runBlocking {
        val d = arcgis("sac", NorthAmericaLayers.sacramento()).load(req(38.5816, -121.4943)) as PointData
        assertEquals(26, d.records.size)
        assertEquals(14, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(9, counts(d)[SafetyCategory.VEHICLE])
        // The server-side filter drops rows without locations from both the local and city queries.
        assertTrue(NorthAmericaLayers.sacramento().extraWhere!!.contains("DOMESTIC VIOLENCE"))
    }

    @Test fun `columbus parses general subjects`() = runBlocking {
        val d = arcgis("columbus", NorthAmericaLayers.columbus()).load(req(39.9612, -83.0007)) as PointData
        assertEquals(13, d.records.size)
        assertEquals(10, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(3, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `omaha parses nibrs categories`() = runBlocking {
        val d = arcgis("omaha", NorthAmericaLayers.omaha()).load(req(41.2565, -95.9345)) as PointData
        assertEquals(31, d.records.size)
        assertEquals(29, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(2, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `nashville parses the metro incidents view`() = runBlocking {
        val d = arcgis("nashville", NorthAmericaLayers.nashville()).load(req(36.1627, -86.7816)) as PointData
        assertEquals(16, d.records.size)
        assertEquals(14, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(2, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `tampa parses the 365-day layer`() = runBlocking {
        val d = arcgis("tampa", NorthAmericaLayers.tampa()).load(req(27.9506, -82.4572)) as PointData
        assertEquals(11, d.records.size)
        assertEquals(6, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(5, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `raleigh parses reported hours`() = runBlocking {
        val d = arcgis("raleigh", NorthAmericaLayers.raleigh()).load(req(35.7796, -78.6382)) as PointData
        assertEquals(16, d.records.size)
        assertEquals(10, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
        assertEquals(2, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(2, counts(d)[SafetyCategory.THEFT_PERSON])
    }

    @Test fun `cleveland parses the live p1rms layer`() = runBlocking {
        val d = arcgis("cleveland", NorthAmericaLayers.cleveland()).load(req(41.4993, -81.6944)) as PointData
        assertEquals(9, d.records.size)
        assertEquals(7, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(1, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(1, counts(d)[SafetyCategory.WEAPONS])
    }

    @Test fun `memphis parses ucr categories`() = runBlocking {
        val d = arcgis("memphis", NorthAmericaLayers.memphis()).load(req(35.1495, -90.0490)) as PointData
        assertEquals(14, d.records.size)
        assertEquals(11, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(3, counts(d)[SafetyCategory.VEHICLE])
    }

    @Test fun `baltimore parses nibrs group a`() = runBlocking {
        val d = arcgis("baltimore", NorthAmericaLayers.baltimore()).load(req(39.2904, -76.6122)) as PointData
        assertEquals(30, d.records.size)
        assertEquals(17, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(9, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(4, counts(d)[SafetyCategory.ROBBERY])
    }

    // ---------- Multi-year ArcGIS ----------

    @Test fun `dc merges the 2025 and 2026 layers`() = runBlocking {
        val src = MultiArcGisSource(
            "dc", "Test", SafetyFetcher(FakeHttp { url ->
                val q = decoded(url)
                if (!q.contains("resultOffset=0")) ok("""{"features":[]}""")
                else if (q.contains("/FeatureServer/7/")) ok(res("na_dc25.json")) else ok(res("na_dc26.json"))
            }),
            listOf(NorthAmericaLayers.dc2025(), NorthAmericaLayers.dc2026()),
        )
        val d = src.load(req(38.9072, -77.0369)) as PointData
        assertEquals(20 + 32, d.records.size)
        assertEquals(16 + 28, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(3 + 4, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(1, counts(d)[SafetyCategory.VIOLENCE])
    }

    @Test fun `dc totals merge both layers and read the uppercase count`() = runBlocking {
        val src = MultiArcGisSource(
            "dc", "Test", SafetyFetcher(FakeHttp { ok("""{"features":[{"attributes":{"OFFENSE":"ROBBERY","N":12}}]}""") }),
            listOf(NorthAmericaLayers.dc2025(), NorthAmericaLayers.dc2026()),
        )
        val t = src.cityTotals(SafetyWindow(LocalDate.of(2026, 11, 30)))!!
        assertEquals(24, t[SafetyCategory.ROBBERY])
    }

    @Test fun `a failed second layer is no data, never a half year`() = runBlocking {
        val src = MultiArcGisSource(
            "dc", "Test", SafetyFetcher(FakeHttp { url ->
                val q = decoded(url)
                if (!q.contains("resultOffset=0")) ok("""{"features":[]}""")
                else if (q.contains("/FeatureServer/7/")) ok(res("na_dc25.json")) else null
            }),
            listOf(NorthAmericaLayers.dc2025(), NorthAmericaLayers.dc2026()),
        )
        assertNull(src.load(req(38.9072, -77.0369)))
    }

    // ---------- Boston ----------

    @Test fun `boston parses the ckan sql rows with text coordinates`() = runBlocking {
        val d = BostonSource(SafetyFetcher(FakeHttp { ok(res("na_boston.json")) })).load(req(42.3601, -71.0589)) as PointData
        assertEquals(34, d.records.size)
        assertEquals(21, counts(d)[SafetyCategory.VIOLENCE])
        assertEquals(7, counts(d)[SafetyCategory.ROBBERY])
        assertEquals(2, counts(d)[SafetyCategory.VEHICLE])
        assertEquals(2, counts(d)[SafetyCategory.WEAPONS])
        assertEquals(1, counts(d)[SafetyCategory.BIKE_THEFT])
        assertEquals(1, counts(d)[SafetyCategory.THEFT_PERSON])
    }

    @Test fun `boston totals skip rows without coordinates`() = runBlocking {
        val t = BostonSource(SafetyFetcher(FakeHttp { ok(res("na_boston_totals.json")) }))
            .cityTotals(SafetyWindow(LocalDate.of(2026, 11, 30)))!!
        assertEquals(4109, t[SafetyCategory.VIOLENCE])
        assertEquals(2695, t[SafetyCategory.VEHICLE])
        assertEquals(568, t[SafetyCategory.ROBBERY])
        assertEquals(421, t[SafetyCategory.BIKE_THEFT])
    }

    // ---------- FBI agency fallback ----------

    private fun fbi(slug: String, ori: String) = FbiSource(
        "fbi-$slug", slug.replaceFirstChar { it.uppercase() }, ori,
        SafetyFetcher(FakeHttp { url ->
            val off = when {
                url.contains("violent-crime") -> "violent"
                url.contains("/robbery") -> "robbery"
                else -> "motor"
            }
            ok(res("na_fbi_${slug}_$off.json"))
        }),
        PAGE_KEY,
    )

    @Test fun `houston scores agency counts against the us rate`() = runBlocking {
        val d = fbi("houston", "TXHPD0000").load(req(29.7604, -95.3698)) as AreaData
        assertEquals("Houston", d.areaName)
        assertEquals(2_413_559, d.residents)
        assertEquals(21424 - 4860, d.counts[SafetyCategory.VIOLENCE])
        assertEquals(4860, d.counts[SafetyCategory.ROBBERY])
        assertEquals(12609, d.counts[SafetyCategory.VEHICLE])
        // US national reference, per 1,000 residents: violent 2.799, robbery 0.499, vehicle 1.998.
        assertEquals(2.799, d.referencePer1000[SafetyCategory.VIOLENCE]!!, 0.05)
        assertEquals(0.499, d.referencePer1000[SafetyCategory.ROBBERY]!!, 0.02)
        assertEquals(1.998, d.referencePer1000[SafetyCategory.VEHICLE]!!, 0.05)
        val a = SafetyScorer.scoreArea(d, LatLng(29.7604, -95.3698), "t", 1L)
        assertEquals("fbi-houston", a.sourceId)
        assertTrue(a.counts[SafetyCategory.VIOLENCE] == 21424 - 4860)
    }

    @Test fun `every fbi fallback parses its saved violent reply`() = runBlocking {
        val cases = mapOf(
            "sanantonio" to 8257, "austin" to 4232, "phoenix" to 11779, "tucson" to 2241,
            "mesa" to 2210, "miami" to 1788, "jacksonville" to 5239, "portland" to 4448,
            "milwaukee" to 6436, "buffalo" to 2015, "rochester" to 1181, "providence" to 560,
            "richmond" to 1042, "birmingham" to 2420, "saltlakecity" to 1921, "hartford" to 562,
            "grandrapids" to 1793, "okc" to 4917, "tulsa" to 3464, "louisville" to 4721,
            "fresno" to 3974, "indianapolis" to 6947, "atlanta" to 3875,
        )
        for ((slug, violent) in cases) {
            val d = fbi(slug, "").load(req(0.0, 0.0)) as AreaData
            // The violent-crime total splits into violence (minus robbery) plus robbery.
            assertEquals(slug, violent, (d.counts[SafetyCategory.VIOLENCE] ?: 0) + (d.counts[SafetyCategory.ROBBERY] ?: 0))
            assertTrue(slug, (d.residents ?: 0) > 0)
            assertTrue(slug, (d.referencePer1000[SafetyCategory.VEHICLE] ?: 0.0) > 0.0)
        }
    }

    @Test fun `an fbi agency with sparse or zero data is no data`() = runBlocking {
        val sparse = FbiSource(
            "fbi-x", "Nowhere", "XX0000000",
            SafetyFetcher(FakeHttp { ok("""{"offenses":{"actuals":{"X Offenses":{"01-2025":null}},"rates":{"United States Offenses":{"01-2025":25.0}},"populations":{"population":{"X":{}}}}""") }),
            PAGE_KEY,
        )
        assertNull(sparse.load(req(0.0, 0.0)))
        val down = FbiSource("fbi-x", "Nowhere", "XX0000000", SafetyFetcher(FakeHttp { null }), PAGE_KEY)
        assertNull(down.load(req(0.0, 0.0)))
    }

    @Test fun `the fbi key is read from the page once and again after a refusal`() = runBlocking {
        val key = "k".repeat(40)
        val http = object : SafetyHttp {
            val urls = ArrayList<String>()
            override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? { urls += url; return ok("""<script src="polyfills-A1.js"></script><script src="main-AB12.js" type="module"></script>""") }
            override suspend fun getBytes(url: String, headers: Map<String, String>): ByteArray? { urls += url; return """a={apiKey:"API_KEY=$key",api:"x"}""".toByteArray() }
        }
        val k = FbiPageKey(SafetyFetcher(http))
        assertEquals(key, k.get()); assertEquals(key, k.get())
        assertEquals(listOf(FbiPageKey.PAGE, FbiPageKey.PAGE + "main-AB12.js"), http.urls)
        k.refused("another key"); k.get(); assertEquals(2, http.urls.size)
        k.refused(key); k.get(); assertEquals(4, http.urls.size)
        k.refused(key); assertNull(k.get()); assertEquals(4, http.urls.size) // refused twice: wait
    }

    @Test fun `an fbi question answered 503 is asked again`() = runBlocking {
        var asked = 0
        val http = FakeHttp { url ->
            if (asked++ % 2 == 0) SafetyReply(503, null) else {
                val off = when { url.contains("violent-crime") -> "violent"; url.contains("/robbery") -> "robbery"; else -> "motor" }
                ok(res("na_fbi_houston_$off.json"))
            }
        }
        val d = FbiSource("fbi-houston", "Houston", "TXHPD0000", SafetyFetcher(http), PAGE_KEY).load(req(29.76, -95.37)) as AreaData
        assertTrue(d.residents!! > 1_000_000)
        assertEquals(6, http.urls.size)
        val down = FakeHttp { SafetyReply(503, null) }
        assertNull(FbiSource("fbi-houston", "Houston", "TXHPD0000", SafetyFetcher(down), PAGE_KEY).load(req(29.76, -95.37)))
        assertEquals(4, down.urls.size)
    }

    @Test fun `a page without a key is no figure and is not read again at once`() = runBlocking {
        var now = 0L
        val http = FakeHttp { ok("<html></html>") }
        val k = FbiPageKey(SafetyFetcher(http), clock = { now })
        assertNull(k.get()); assertNull(k.get()); assertEquals(1, http.urls.size)
        now += FbiPageKey.RETRY_MS; assertNull(k.get()); assertEquals(2, http.urls.size)
    }

    // ---------- Malformed replies ----------

    @Test fun `malformed replies give no data without throwing`() = runBlocking {
        val bad = FakeHttp { ok("""{"features":"oops"}""") }
        assertNull(ArcGisSource("t", "T", SafetyFetcher(bad), NorthAmericaLayers.ottawa()).load(req(45.4215, -75.6972)))
        val badSoc = FakeHttp { ok("""{"not":"an array"}""") }
        assertNull(SocrataSource("t", "T", SafetyFetcher(badSoc), listOf(NorthAmericaTables.lapd())).load(req(34.0522, -118.2437)))
        assertNull(BostonSource(SafetyFetcher(badSoc)).load(req(42.3601, -71.0589)))
        assertNull(FbiSource("fbi-x", "Nowhere", "XX", SafetyFetcher(badSoc), PAGE_KEY).load(req(0.0, 0.0)))
        val down = FakeHttp { null }
        assertNull(ArcGisSource("t", "T", SafetyFetcher(down), NorthAmericaLayers.ottawa()).load(req(45.4215, -75.6972)))
    }

    // ---------- Coverage boxes ----------

    @Test fun `profile boxes hold their city but not a point 200 km away`() {
        val cities = mapOf(
            "lapd" to LatLng(34.0522, -118.2437),
            "dallas" to LatLng(32.7767, -96.7970),
            "kcmo" to LatLng(39.0997, -94.5786),
            "cincinnati" to LatLng(39.1031, -84.5120),
            "baton-rouge" to LatLng(30.4515, -91.1871),
            "ottawa" to LatLng(45.4215, -75.6972),
            "york" to LatLng(43.8561, -79.3370),
            "halton" to LatLng(43.4474, -79.6838),
            "windsor" to LatLng(42.3149, -83.0364),
            "detroit" to LatLng(42.3314, -83.0458),
            "minneapolis" to LatLng(44.9778, -93.2650),
            "charlotte" to LatLng(35.2271, -80.8431),
            "las-vegas" to LatLng(36.1699, -115.1398),
            "philadelphia" to LatLng(39.9526, -75.1652),
            "sacramento" to LatLng(38.5816, -121.4943),
            "columbus" to LatLng(39.9612, -83.0007),
            "omaha" to LatLng(41.2565, -95.9345),
            "nashville-mnpd" to LatLng(36.1627, -86.7816),
            "tampa" to LatLng(27.9506, -82.4572),
            "raleigh" to LatLng(35.7796, -78.6382),
            "cleveland" to LatLng(41.4993, -81.6944),
            "memphis" to LatLng(35.1495, -90.0490),
            "baltimore" to LatLng(39.2904, -76.6122),
            "dc" to LatLng(38.9072, -77.0369),
            "boston" to LatLng(42.3601, -71.0589),
        )
        val sources = SafetySources.default(SafetyFetcher(FakeHttp { null }))
        for ((id, p) in cities) {
            val profile = SafetyProfiles.at(p)
            assertEquals(id, profile?.id)
            assertTrue(id, profile!!.sourceId in sources)
            assertTrue(id, SafetyProfiles.at(LatLng(p.lat + 2.0, p.lng))?.id != profile?.id)
        }
        for (slug in listOf("houston", "phoenix", "miami", "portland", "atlanta")) {
            val profile = SafetyProfiles.byId("fbi-$slug")!!
            assertTrue(slug, profile.sourceId in sources)
        }
    }
}

/** A page key for tests of [FbiSource]: the page and its script answer, no network. */
internal val PAGE_KEY = FbiPageKey(SafetyFetcher(object : SafetyHttp {
    override suspend fun get(url: String, headers: Map<String, String>, body: String?) = SafetyReply(200, """<script src="main-T.js">""")
    override suspend fun getBytes(url: String, headers: Map<String, String>) = "API_KEY=${"t".repeat(40)}".toByteArray()
}))
