package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class SafetyRepositoryTest {
    // Synthetic points on the London and New York boxes of the profile table; no real place is meant.
    private val gridLondon = LatLng(51.5000, -0.1200)
    private val gridNy = LatLng(40.7500, -73.9800)
    private val today = LocalDate.of(2026, 11, 29)

    private class Clock(var now: Long = 1_000_000_000L) : () -> Long {
        override fun invoke() = now
    }

    /** Reports per month that make [ratio] times London's typical violence count over 12 months. */
    private fun perMonth(ratio: Double): Int =
        Math.ceil((ratio * (SafetyModel.expected(SafetyCategory.VIOLENCE, 1.0, null, 12) + SafetyModel.SMOOTH) - SafetyModel.SMOOTH) / 12.0).toInt()

    private fun ukBody(n: Int, month: String, at: LatLng) = (0 until n).joinToString(",", "[", "]") {
        """{"category":"violent-crime","location":{"latitude":"${at.lat}","longitude":"${at.lng}"},"month":"$month"}"""
    }

    private fun ukHttp(perMonth: Int, at: LatLng) = FakeHttp { url -> ok(ukBody(perMonth, url.substringAfter("date="), at)) }

    private fun repo(
        http: FakeHttp, clock: Clock = Clock(), store: SafetyStore = MemorySafetyStore(), exposure: ExposureSource? = null,
    ): SafetyRepository {
        val f = SafetyFetcher(http, clock)
        return SafetyRepository(SafetySources.default(f), exposure, null, store, clock, { today })
    }

    @Test fun `first lookup costs one request per month and a re-open inside the window costs none`() = runBlocking {
        val http = ukHttp(perMonth(6.0), gridLondon)
        val r = repo(http)
        val a = r.assess(gridLondon)!!
        assertEquals(13, http.urls.size) // 12 months plus one last-updated
        assertEquals(12 * perMonth(6.0), a.counts.getValue(SafetyCategory.VIOLENCE))
        assertEquals(SafetyLevel.VERY_HIGH, a.notices.single().level)
        assertEquals("London", a.cityName)
        assertEquals("UK Police open data (Open Government Licence)", a.attribution)
        assertFalse(a.exposureAdjusted)
        assertNotNull(r.assess(gridLondon))
        assertNotNull(r.assess(LatLng(gridLondon.lat + 0.0003, gridLondon.lng))) // same grid cell
        assertEquals(13, http.urls.size)
    }

    @Test fun `exposure is asked once per lookup and applied`() = runBlocking {
        val http = ukHttp(perMonth(2.4), gridLondon)
        var asked = 0
        val busy = object : ExposureSource {
            override suspend fun at(lat: Double, lng: Double, radiusM: Int): Exposure? { asked++; return Exposure(3000, 600, 20) }
        }
        val a = repo(http, exposure = busy).assess(gridLondon)!!
        assertEquals(1, asked)
        assertTrue(a.exposureAdjusted)
        assertTrue(a.notices.isEmpty()) // 2.4x the typical circle, but about a quarter of what 5,600 exposure units would expect
        val b = repo(ukHttp(perMonth(2.4), gridLondon)).assess(gridLondon)!!
        assertFalse(b.exposureAdjusted)
        assertEquals(1, b.notices.size) // the same reports against the typical circle
    }

    @Test fun `the answer survives a restart through the file store and expires after 30 days`() = runBlocking {
        val file = File.createTempFile("safety", ".json")
        try {
            val clock = Clock()
            val http = ukHttp(perMonth(2.4), gridLondon)
            val first = repo(http, clock, FileSafetyStore(file)).assess(gridLondon)!!
            val again = repo(http, clock, FileSafetyStore(file))
            val cached = again.cached(gridLondon)!!
            assertEquals(13, http.urls.size)
            assertEquals(first.notices.single().text, cached.notices.single().text)
            assertEquals(first.counts, cached.counts)
            assertEquals(first.periodLabel, cached.periodLabel)
            clock.now += 31L * 24 * 3_600_000
            assertNull(again.cached(gridLondon))
            again.assess(gridLondon)
            assertEquals(26, http.urls.size)
        } finally {
            file.delete()
        }
    }

    @Test fun `concurrent callers for one cell share one lookup`() = runBlocking {
        val http = ukHttp(3, gridLondon)
        val r = repo(http)
        val all = (0 until 5).map { async { r.assess(gridLondon) } }.awaitAll()
        assertTrue(all.all { it != null })
        assertEquals(13, http.urls.size) // 12 months plus one last-updated
    }

    @Test fun `a failed lookup is remembered briefly and retried after`() = runBlocking {
        val clock = Clock()
        var up = false
        val http = FakeHttp { url -> if (up) ok(ukBody(40, url.substringAfter("date="), gridLondon)) else null }
        val r = repo(http, clock)
        assertNull(r.assess(gridLondon))
        val spent = http.urls.size
        assertNull(r.assess(gridLondon))
        assertEquals(spent, http.urls.size)
        up = true
        clock.now += 11 * 60_000L
        assertNotNull(r.assess(gridLondon))
    }

    @Test fun `places no source covers answer null with no request and covers says so`() = runBlocking {
        val http = FakeHttp { null }
        val r = repo(http)
        val ocean = LatLng(0.0, -30.0)
        assertFalse(r.covers(ocean))
        assertTrue(r.covers(gridLondon))
        assertTrue(r.covers(gridNy))
        assertNull(r.assess(ocean))
        assertNull(r.cached(ocean))
        assertEquals(0, http.urls.size)
    }

    @Test fun `a city baseline is computed once per city and shared by every place in it`() = runBlocking {
        val http = FakeHttp { url ->
            val q = decoded(url)
            when {
                q.contains("count(*) as n") -> ok("""[{"ofns_desc":"ROBBERY","pd_desc":"ROBBERY,OPEN AREA","n":"4000"},{"ofns_desc":"FELONY ASSAULT","pd_desc":"ASSAULT 2","n":"20000"}]""")
                else -> ok("""[{"cmplnt_fr_dt":"2026-03-04T00:00:00.000","cmplnt_fr_tm":"21:12:00","ofns_desc":"ROBBERY","pd_desc":"ROBBERY,OPEN AREA","latitude":"40.7500","longitude":"-73.9800"}]""")
            }
        }
        val r = repo(http)
        val a = r.assess(gridNy)!!
        val totals = http.urls.count { decoded(it).contains("count(*) as n") }
        assertEquals(2, totals) // one aggregate per table (historic and year to date)
        assertEquals(4, http.urls.size) // plus one query per table for the place
        assertEquals("New York City", a.cityName)
        r.assess(LatLng(gridNy.lat + 0.05, gridNy.lng + 0.05))
        assertEquals(2, http.urls.count { decoded(it).contains("count(*) as n") })
        assertEquals(6, http.urls.size)
    }

    @Test fun `a city whose totals cannot be read gives no answer rather than a wrong one`() = runBlocking {
        val http = FakeHttp { url -> if (decoded(url).contains("count(*) as n")) null else ok("[]") }
        val r = repo(http)
        assertNull(r.assess(gridNy))
        assertNull(r.cached(gridNy))
    }

    @Test fun `snap keeps a place inside its own grid cell`() {
        val r = repo(FakeHttp { null })
        val s = r.snap(gridLondon)
        assertTrue(Math.abs(s.lat - gridLondon.lat) <= SafetyRepository.CELL_DEG)
        assertEquals(s, r.snap(LatLng(s.lat + 0.0005, s.lng - 0.0005)))
    }

    @Test fun `profiles pick the most specific box and every profile has a wired source`() {
        assertEquals("london", SafetyProfiles.at(gridLondon)!!.id)
        assertEquals("ewni", SafetyProfiles.at(LatLng(53.4, -2.2))!!.id)
        assertEquals("nyc", SafetyProfiles.at(gridNy)!!.id)
        assertNull(SafetyProfiles.at(LatLng(38.5449, -121.7405)))
        val sources = SafetySources.default(SafetyFetcher(FakeHttp { null }))
        SafetyProfiles.all.forEach { assertTrue(it.id, it.sourceId in sources) }
    }
}
