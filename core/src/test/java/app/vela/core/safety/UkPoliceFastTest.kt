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

/** The fast UK point path: poly box, retries, last-updated, true-zero months, stale store hits. */
class UkPoliceFastTest {
    private val grid = LatLng(51.5000, -0.1200)
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val req = SafetyRequest(grid, window)

    private fun crime(cat: String, month: String) =
        """{"category":"$cat","location":{"latitude":"51.50000","longitude":"-0.12000"},"month":"$month"}"""

    private fun crimes(n: Int, month: String, cat: String = "violent-crime") =
        ok((0 until n).joinToString(",", "[", "]") { crime(cat, month) })

    @Test fun `point months use a small poly box and the heat radius keeps the wide request`() = runBlocking {
        val http = FakeHttp { url ->
            if (url.contains("crime-last-updated")) ok("""{"date":"2026-09-01"}""")
            else crimes(2, url.substringAfter("date="))
        }
        val src = UkPoliceSource(SafetyFetcher(http))
        val d = src.load(req) as PointData
        assertEquals(12, d.monthsCovered)
        val crimes = http.urls.filter { it.contains("crimes-street") }
        assertEquals(12, crimes.size)
        assertEquals(13, http.urls.size) // plus one last-updated
        assertTrue(crimes.first(), crimes.all { it.contains("poly=") && it.contains("date=") })
        assertTrue(crimes.first(), crimes.first().contains("poly=51.50407,-0.12649"))
        val wide = src.load(SafetyRequest(grid, window, 600)) as PointData
        assertEquals(12, wide.monthsCovered)
        val wideUrls = http.urls.filter { it.contains("crimes-street") }.drop(12)
        assertEquals(12, wideUrls.size)
        assertTrue(wideUrls.first(), wideUrls.all { it.contains("lat=51.50000&lng=-0.12000") && !it.contains("poly=") })
    }

    @Test fun `a 429 is retried for that month without backing off the host`() = runBlocking {
        val seen = java.util.concurrent.atomic.AtomicInteger(0)
        val http = FakeHttp { url ->
            when {
                url.contains("crime-last-updated") -> ok("""{"date":"2026-09-01"}""")
                url.contains("date=2026-09") && seen.getAndIncrement() == 0 -> SafetyReply(429, null)
                else -> crimes(2, url.substringAfter("date="))
            }
        }
        val fetcher = SafetyFetcher(http)
        val d = UkPoliceSource(fetcher, retryFirstMs = 0L, retrySecondMs = 0L).load(req) as PointData
        assertEquals(12, d.monthsCovered)
        assertEquals(2, http.urls.count { it.contains("date=2026-09") })
        assertEquals(14, http.urls.size) // 12 months + 1 retry + 1 last-updated
        assertFalse(fetcher.backingOff("https://data.police.uk/api/crimes-street/all-crime?poly=x&date=2026-09"))
    }

    @Test fun `three consecutive refusals back off the host`() = runBlocking {
        val http = FakeHttp { url ->
            if (url.contains("crime-last-updated")) SafetyReply(429, null) else SafetyReply(429, null)
        }
        val fetcher = SafetyFetcher(http)
        assertNull(UkPoliceSource(fetcher, retryFirstMs = 0L, retrySecondMs = 0L).load(req))
        assertTrue(fetcher.backingOff("https://data.police.uk/api/crimes-street/all-crime?poly=x&date=2026-09"))
        val spent = http.urls.size
        assertNull(fetcher.get("https://data.police.uk/api/crimes-street/all-crime?poly=x&date=2026-09"))
        assertEquals(spent, http.urls.size) // backing off: no network
    }

    @Test fun `last-updated decides the newest month and is asked once per session`() = runBlocking {
        val http = FakeHttp { url ->
            if (url.contains("crime-last-updated")) ok("""{"date":"2026-09-01"}""")
            else crimes(1, url.substringAfter("date="))
        }
        val src = UkPoliceSource(SafetyFetcher(http))
        val dec = SafetyRequest(grid, SafetyWindow(LocalDate.of(2026, 12, 15)))
        val d = src.load(dec) as PointData // fallback would say 2026-10; last-updated says 2026-09
        assertEquals("Oct 2025 to Sep 2026", d.periodLabel)
        src.load(dec)
        assertEquals(1, http.urls.count { it.contains("crime-last-updated") })
    }

    @Test fun `an empty month inside the range is a true zero and an all-empty year is no answer`() = runBlocking {
        val http = FakeHttp { url ->
            if (url.contains("crime-last-updated")) ok("""{"date":"2026-09-01"}""")
            else if (url.endsWith("date=2026-09")) ok("[]")
            else crimes(1, url.substringAfter("date="), "robbery")
        }
        val d = UkPoliceSource(SafetyFetcher(http)).load(req) as PointData
        assertEquals(12, d.monthsCovered)
        assertEquals(11, d.records.size)
        assertEquals("Oct 2025 to Sep 2026", d.periodLabel)
        assertNull(UkPoliceSource(SafetyFetcher(FakeHttp { ok("[]") })).load(req))
    }

    @Test fun `a stored answer shows at once and is gone after 14 days`() = runBlocking {
        var up = true
        val http = FakeHttp { url ->
            if (!up) null else crimes(40, url.substringAfter("date="))
        }
        var now = 1_000_000_000L
        val repo = SafetyRepository(
            SafetySources.default(SafetyFetcher(http)), store = MemorySafetyStore(),
            clock = { now }, today = { LocalDate.of(2026, 11, 29) },
        )
        val first = repo.assess(grid)!!
        assertEquals(SafetyTier.POINT, first.tier)
        now += 8L * 24 * 3_600_000 // stale but inside the 14-day UK expiry
        up = false
        val second = repo.assess(grid)!!
        assertEquals(first.notices.single().text, second.notices.single().text)
        now += 7L * 24 * 3_600_000 // 15 days: expired, and the network is still down
        assertNull(repo.cached(grid))
    }
}
