package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** An answer taken while a feed refills its table is not kept, and the tables of a new year are found in the portals' own lists (both 2026-12-25). Lists as sent, cut only. */
class RefillAndNewYearTest {
    private fun res(name: String) = (javaClass.getResourceAsStream("/safety/$name") ?: error("missing $name")).readBytes().decodeToString()
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val here = LatLng(53.5438, -113.4909)
    private val elsewhere = LatLng(53.5238, -113.5250)

    /** Edmonton as it answers: [rows] violent crimes at the place asked, [city] in all. */
    private class Feed(var rows: Int, var city: Int) : SafetySource {
        @Volatile var asked = 0
        @Volatile var counted = 0
        override val id = "edmonton"
        override val attribution = "t"
        override suspend fun load(req: SafetyRequest): SafetyData? {
            asked++
            if (rows == 0) return null // as [ArcGisSource] answers for an empty table
            return PointData(id, List(rows) { CrimeRecord(req.center.lat, req.center.lng, SafetyCategory.VIOLENCE, req.window.end.toEpochDay() - 1 - it % 300) }, "p")
        }
        override suspend fun cityTotals(window: SafetyWindow): Map<SafetyCategory, Int>? = (if (city == 0) null else mapOf(SafetyCategory.VIOLENCE to city)).also { counted++ }
    }

    @Volatile private var now = 1_800_000_000_000L
    /** The time each place's answer was last stored under; the city's own entries are left out. */
    private val places = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val store = object : SafetyStore {
        val kept = MemorySafetyStore()
        override fun get(key: String) = kept.get(key)
        override fun put(key: String, atMs: Long, json: String) {
            kept.put(key, atMs, json)
            if (!key.startsWith("b:") && !key.startsWith("t:")) places[key] = atMs
        }
    }

    /** Waits for what the repository does in the background. */
    private suspend fun until(done: () -> Boolean) = withTimeout(5_000) { while (!done()) delay(5) }
    private fun repo(f: Feed) = SafetyRepository(mapOf("edmonton" to f), store = store, clock = { now }, today = { LocalDate.of(2026, 12, 25) })
    private suspend fun SafetyRepository.crimes(p: LatLng) = assess(p)!!.counts.getValue(SafetyCategory.VIOLENCE)

    @Test fun `56 of 560 crimes never replace the older answer, and the feed is asked again after an hour`() = runBlocking {
        val f = Feed(560, 9000)
        val r = repo(f)
        assertEquals(560, r.crimes(here))
        now += 31 * day
        f.rows = 56; f.city = 900 // the city's rates ran out the same day: they are not taken from the part either
        assertEquals("the older answer stays", 560, r.crimes(here))
        assertEquals(2, f.asked)
        now += hour / 2
        assertEquals(560, r.crimes(here))
        assertEquals("not asked again within the hour", 2, f.asked)
        now += hour
        f.rows = 575; f.city = 9000
        assertEquals(575, r.crimes(here))
        now += 6 * day
        assertEquals(575, r.crimes(here))
        assertEquals("a full answer is kept for its time", 3, f.asked)
    }

    @Test fun `the refresh in the background after a week does not let a part in either`() = runBlocking {
        val f = Feed(560, 9000)
        val r = repo(f)
        r.crimes(here)
        now += 8 * day
        f.rows = 56; f.city = 900
        assertEquals(560, r.crimes(here))
        until { places.values.single() == now - 30 * day + hour }
        now += hour / 2
        assertEquals(560, r.crimes(here))
        assertEquals("not asked again within the hour", 2, f.asked)
    }

    @Test fun `an emptied table shows the older answer too, and a lasting drop is believed after three days`() = runBlocking {
        val f = Feed(560, 9000)
        val r = repo(f)
        r.crimes(here)
        now += 31 * day
        f.rows = 0; f.city = 0
        assertEquals(560, r.crimes(here))
        f.rows = 100; f.city = 9000
        now += 3 * day
        assertEquals(100, r.crimes(here))
    }

    @Test fun `a place without an older answer is judged by the city's count`() = runBlocking {
        val f = Feed(560, 9000)
        val r = repo(f)
        r.crimes(here)
        now += 2 * hour
        f.rows = 56; f.city = 900
        assertEquals("shown at once", 56, r.crimes(elsewhere))
        until { f.counted == 2 }
        now += hour + 1
        f.rows = 560; f.city = 9000
        assertEquals("kept for an hour only", 560, r.crimes(elsewhere))
        until { places.values.max() == now }
        now += 6 * day
        val n = f.asked
        r.crimes(elsewhere)
        assertEquals("the whole answer is kept for its time", n, f.asked)
    }

    @Test fun `city rates taken from a part are taken anew`() = runBlocking {
        val f = Feed(56, 900)
        val r = repo(f)
        r.crimes(here)
        now += 2 * hour
        f.rows = 560; f.city = 9000
        r.crimes(elsewhere)
        until { store.get("t:edmonton")?.second == "9000" }
        now += hour + 1
        val before = f.asked
        r.crimes(elsewhere)
        assertEquals("asked again, with them", before + 1, f.asked)
    }

    private fun web(list: String) = FakeHttp { url ->
        when {
            "catalog/v1" in url || url.endsWith("FEEDS/MPD/FeatureServer?f=json") -> ok(list)
            "data.kcmo.org/resource" in url -> ok("[]")
            else -> ok("""{"features":[]}""")
        }
    }

    @Test fun `on january 3 washington reads the layer of 2027 it finds in the service's list, and both years before`() = runBlocking {
        val http = web(res("live_dc_layers.json"))
        val dc = SafetySources.default(SafetyFetcher(http)).getValue("dc")
        val req = SafetyRequest(LatLng(38.9000, -77.0230), SafetyWindow(LocalDate.of(2027, 1, 3)))
        dc.load(req)
        assertEquals(listOf("7", "41", "8"), http.urls.filter { "/query" in it }.map { it.substringAfter("FeatureServer/").substringBefore("/query") })
        dc.load(req)
        assertEquals("the list is asked once", 1, http.urls.count { it.endsWith("?f=json") })
    }

    @Test fun `on january 3 kansas city answers from the known years while the new table is not in the catalog, and asks for it once a day`() = runBlocking {
        val http = web(res("live_kcmo_catalog.json"))
        val kc = SafetySources.default(SafetyFetcher(http)).getValue("kcmo")
        val req = SafetyRequest(LatLng(39.0997, -94.5786), SafetyWindow(LocalDate.of(2027, 1, 3)))
        kc.load(req); kc.load(req)
        val tables = http.urls.filter { "/resource/" in it }.map { it.substringAfter("/resource/").substringBefore(".json") }
        assertEquals(listOf("dmnp-9ajg", "f7wj-ckmw", "dmnp-9ajg", "f7wj-ckmw"), tables)
        assertTrue(decoded(http.urls.first { "f7wj-ckmw" in it }), "from_date <= '2027-01-03T23:59:59'" in decoded(http.urls.first { "f7wj-ckmw" in it }))
        assertEquals(1, http.urls.count { "catalog/v1" in it })
        // The catalog as sent names 2026: a build that only knew 2025 finds it there.
        val years = NorthAmericaTables.kcmoYears(SafetyFetcher(web(res("live_kcmo_catalog.json"))), known = mapOf(2025 to "dmnp-9ajg"))
        assertEquals(listOf("dmnp-9ajg", "f7wj-ckmw"), years.ids(SafetyWindow(LocalDate.of(2026, 12, 25))))
    }

    @Test fun `on january 3 france reads last year's edition while the new one is not out`() = runBlocking {
        val http = FakeHttp { url ->
            when {
                "geo.api.gouv.fr" in url -> ok("""[{"nom":"Testville","code":"12345","population":50000}]""")
                "CODGEO_2026__exact=12345&annee__exact=2025" in url -> ok(res("fr_ssmsi_75101.json"))
                "CODGEO_2026" in url -> ok("""{"data": []}""")
                else -> null
            }
        }
        val d = FranceSource(SafetyFetcher(http)).load(SafetyRequest(LatLng(48.8606, 2.3376), SafetyWindow(LocalDate.of(2027, 1, 3)))) as AreaData
        assertEquals("Testville", d.areaName)
        assertEquals("2025", d.period)
    }

    @Test fun `boston's twelve months end on the last day with positions and say so`() = runBlocking {
        val http = FakeHttp { ok(res("live_boston.json")) }
        val src = BostonSource(SafetyFetcher(object : SafetyHttp {
            override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? =
                if ("count(\\\"Lat\\\")" in body!!) ok(res("live_boston_days.json")) else http.get(url, headers, body)
        }))
        val req = SafetyRequest(LatLng(42.3554, -71.0605), SafetyWindow(LocalDate.of(2026, 12, 25)))
        val d = src.load(req) as PointData
        assertEquals("Nov 2025 to Oct 27, 2026", d.periodLabel)
        assertEquals("in the 12 months to Oct 27", d.span)
        assertEquals(LocalDate.of(2025, 10, 28).toEpochDay(), d.currentFromDay)
        assertTrue(http.bodies.single(), "< '2026-10-28'" in http.bodies.single())
        assertEquals("from Nov 2025 to Oct 27, 2026", SafetyPageModels.periodText(d.periodLabel, FigureScope.POINT))
    }
}
