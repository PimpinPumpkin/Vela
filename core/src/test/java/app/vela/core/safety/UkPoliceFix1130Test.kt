package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Review fixes for sp-ukpolice-1130 (REVIEW-A1-1): one test per point. */
class UkPoliceFix1130Test {
    private val grid = LatLng(51.5000, -0.1200)
    private val window = SafetyWindow(LocalDate.of(2026, 11, 29))
    private val req = SafetyRequest(grid, window)

    private fun crime(month: String) =
        """{"category":"violent-crime","location":{"latitude":"51.50000","longitude":"-0.12000"},"month":"$month"}"""

    private fun crimes(n: Int, month: String) = ok((0 until n).joinToString(",", "[", "]") { crime(month) })

    @Test fun `P1 burst of throttled 429s does not back off the host`() = runBlocking {
        // Every month's first attempt is throttled; every retry succeeds. New code never counts
        // a throttled retry, so all 12 months land with no host backoff. Old code counted the first
        // three concurrent 429s, backed the host off, and failed every remaining month.
        val seen = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
        val http = FakeHttp { url ->
            if (url.contains("crime-last-updated")) ok("""{"date":"2026-09-01"}""")
            else if (seen.add(url)) SafetyReply(429, null)
            else crimes(2, url.substringAfter("date="))
        }
        val fetcher = SafetyFetcher(http)
        val d = UkPoliceSource(fetcher, retryFirstMs = 0L, retrySecondMs = 0L).load(req) as PointData
        assertEquals(12, d.monthsCovered)
        assertEquals(25, http.urls.size) // 12 months + 12 retries + 1 last-updated
        assertFalse(fetcher.backingOff("https://data.police.uk/api/crimes-street/all-crime?poly=x&date=2026-09"))
    }

    @Test fun `P1 throttled retries do not count but the exhausted month does`() = runBlocking {
        val http = FakeHttp { SafetyReply(429, null) }
        val f = SafetyFetcher(http)
        val url = "https://data.police.uk/api/x"
        repeat(2) { f.getWithStatus(url, countThrottle = false) }
        assertFalse(f.backingOff(url)) // two throttled retries: not counted
        f.getWithStatus(url) // the exhausted month counts: 1 run, still no backoff
        assertFalse(f.backingOff(url))
        f.getWithStatus(url)
        f.getWithStatus(url) // 3 counted runs -> backoff
        assertTrue(f.backingOff(url))
    }

    @Test fun `P2 retryAfterMs caps overlong values and never overflows`() {
        assertNull(OkHttpSafetyHttp.retryAfterMs("3600"))
        assertNull(OkHttpSafetyHttp.retryAfterMs("16"))
        assertEquals(15_000L, OkHttpSafetyHttp.retryAfterMs("15"))
        assertEquals(2_000L, OkHttpSafetyHttp.retryAfterMs("2"))
        assertNull(OkHttpSafetyHttp.retryAfterMs("9223372036854775807")) // overflow would wrap negative
        assertNull(OkHttpSafetyHttp.retryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT"))
        assertNull(OkHttpSafetyHttp.retryAfterMs("garbage"))
        assertNull(OkHttpSafetyHttp.retryAfterMs("-1"))
    }

    @Test fun `P2 an overlong Retry-After does not stall the lookup`() = runBlocking {
        val seen = AtomicInteger(0)
        // The header goes through the real parser: "3600" is capped to null, so the month falls back to retryFirstMs.
        val overlong = OkHttpSafetyHttp.retryAfterMs("3600")
        assertNull(overlong)
        val http = FakeHttp { url ->
            if (url.contains("crime-last-updated")) ok("""{"date":"2026-09-01"}""")
            else if (url.contains("date=2026-09") && seen.getAndIncrement() == 0) SafetyReply(429, null, overlong)
            else crimes(2, url.substringAfter("date="))
        }
        // Old code would delay 3600 s holding every GATE permit; capped it falls back to retryFirstMs (0 here).
        val d = UkPoliceSource(SafetyFetcher(http), retryFirstMs = 0L, retrySecondMs = 0L).load(req) as PointData
        assertEquals(12, d.monthsCovered)
        assertEquals(2, http.urls.count { it.contains("date=2026-09") })
    }

    @Test fun `P3 a failed last-updated is retried instead of cached`() = runBlocking {
        var up = false
        val http = FakeHttp { url ->
            if (url.contains("crime-last-updated")) {
                if (!up) null else ok("""{"date":"2026-06-01"}""")
            } else crimes(1, url.substringAfter("date="))
        }
        var now = 1_000_000_000L
        val src = UkPoliceSource(SafetyFetcher(http), clock = { now })
        val first = src.load(req) as PointData // offline: fallback Sep 2026
        assertEquals("Oct 2025 to Sep 2026", first.periodLabel)
        assertEquals(1, http.urls.count { it.contains("crime-last-updated") })
        up = true
        now += 60_000L // well inside the 6 h TTL: a cached fallback would still win
        val second = src.load(req) as PointData // recovered: last-updated Jun 2026
        assertEquals("Jul 2025 to Jun 2026", second.periodLabel)
        assertEquals(2, http.urls.count { it.contains("crime-last-updated") })
    }

    @Test fun `P4 cancelling assess cancels the exposure fetch`() = runBlocking {
        val http = FakeHttp { url ->
            if (url.contains("crime-last-updated")) ok("""{"date":"2026-09-01"}""")
            else crimes(20, url.substringAfter("date="))
        }
        val started = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        val slow = object : ExposureSource {
            override suspend fun at(lat: Double, lng: Double, radiusM: Int): Exposure? {
                started.set(true)
                try {
                    delay(30_000L)
                    return Exposure(3000, 600, 20)
                } catch (e: CancellationException) {
                    cancelled.set(true)
                    throw e
                }
            }
        }
        var now = 1_000_000_000L
        val r = SafetyRepository(
            SafetySources.default(SafetyFetcher(http)), slow, null,
            MemorySafetyStore(), { now }, { LocalDate.of(2026, 11, 29) },
        )
        val job = async { r.assess(grid) }
        var waited = 0
        while (!started.get() && waited < 5_000) { delay(50); waited += 50 }
        assertTrue("exposure never started", started.get())
        job.cancelAndJoin()
        var waited2 = 0
        while (!cancelled.get() && waited2 < 2_000) { delay(50); waited2 += 50 }
        assertTrue("exposure fetch leaked after assess was cancelled", cancelled.get())
    }

    @Test fun `P5 a failing background refresh cools down while the stale answer is served`() = runBlocking {
        var up = true
        val http = FakeHttp { url ->
            if (!up) ok("junk") // parses to no month, but 200s never trip the host backoff
            else if (url.contains("crime-last-updated")) ok("""{"date":"2026-09-01"}""")
            else crimes(40, url.substringAfter("date="))
        }
        var now = 1_000_000_000L
        val r = SafetyRepository(
            SafetySources.default(SafetyFetcher(http)), null, null,
            MemorySafetyStore(), { now }, { LocalDate.of(2026, 11, 29) },
        )
        val first = r.assess(grid)!!
        assertEquals(SafetyTier.POINT, first.tier)
        val base = http.urls.size
        now += 8L * 24 * 3_600_000 // stale but inside the 14-day expiry
        up = false
        repeat(3) { assertEquals(first.notices.single().text, r.assess(grid)!!.notices.single().text) }
        var waited = 0
        while (http.urls.size < base + 12 && waited < 10_000) { delay(50); waited += 50 }
        val afterFirst = http.urls.size
        assertTrue("background refresh never ran", afterFirst >= base + 12)
        delay(800) // let any queued duplicate refreshes finish
        repeat(2) { r.assess(grid) }
        delay(800)
        assertEquals(afterFirst, http.urls.size) // one failing batch, then cooldown: no retry storm
        assertEquals(first.notices.single().text, r.assess(grid)!!.notices.single().text) // stale still served
    }
}
