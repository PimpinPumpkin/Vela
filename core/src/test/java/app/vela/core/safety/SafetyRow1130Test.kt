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

/** sp-safetyrow-1130: a central London place gets its street-level answer. */
class SafetyRow1130Test {
    private val liberty = LatLng(51.5139, -0.1403)
    private val today = { LocalDate.of(2026, 11, 29) }

    private fun crimes(n: Int, month: String): SafetyReply = ok(
        (0 until n).joinToString(",", "[", "]") {
            """{"category":"theft-from-the-person","location":{"latitude":"51.51375","longitude":"-0.14125"},"month":"$month"}"""
        },
    )

    @Test fun `a central London place is answered at street level and tracks pickpocketing`() = runBlocking {
        val http = FakeHttp { url ->
            if (url.contains("crime-last-updated")) ok("""{"date":"2026-09-01"}""") else crimes(60, url.substringAfter("date="))
        }
        val repo = SafetyRepository(SafetySources.default(SafetyFetcher(http)), store = MemorySafetyStore(), today = today)
        val a = repo.assess(liberty)!!
        assertEquals(SafetyTier.POINT, a.tier)
        assertNotNull(a.counts[SafetyCategory.THEFT_PERSON])
        assertTrue(a.counts.getValue(SafetyCategory.THEFT_PERSON) > 0)
    }

    @Test fun `a failed street-level UK lookup is retried after a minute, not ten`() = runBlocking {
        var up = false
        val http = FakeHttp { url ->
            if (!up) null else if (url.contains("crime-last-updated")) ok("""{"date":"2026-09-01"}""") else crimes(60, url.substringAfter("date="))
        }
        var now = 1_000_000_000L
        val repo = SafetyRepository(
            SafetySources.default(SafetyFetcher(http, { now }, backoffBaseMs = 1_000)), store = MemorySafetyStore(),
            clock = { now }, today = today,
        )
        assertNull(repo.assess(liberty))
        up = true
        now += 20_000L
        assertNull(repo.assess(liberty)) // inside the one-minute cooldown: no new lookup
        now += 60_000L
        assertEquals(SafetyTier.POINT, repo.assess(liberty)!!.tier)
    }
}
