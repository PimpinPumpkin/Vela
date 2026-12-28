package app.vela.web

import org.junit.Assert.assertEquals
import org.junit.Test

/** The per-place `VelaSession: place ...` line the phone check reads over days. */
class GoogleStandingLineTest {
    @Test fun `a limited load reads at a glance`() {
        val line = GoogleStanding.placeLine(
            limited = true,
            photos = GoogleStanding.photoText(10, hasMore = true, answered = true, cached = false),
            reviews = GoogleStanding.reviewText(5, limited = true, cached = false),
            sessionAgeMs = 31L * 3600_000 + 59_000, mode = "never",
            ua = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/157.0.0.0 Mobile Safari/537.36",
            persisted = true,
        )
        assertEquals("place standing=limited photos=10+ reviews=5(limited) session=31h mode=never ua=android-chrome-157 jar=disk", line)
    }

    @Test fun `missing halves and cache hits are marked`() {
        val line = GoogleStanding.placeLine(
            limited = false, photos = GoogleStanding.photoText(50, hasMore = true, answered = true, cached = true), reviews = null,
            sessionAgeMs = -1L, mode = "week",
            ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/155.0.0.0 Safari/537.36",
            persisted = false,
        )
        assertEquals("place standing=full photos=50+(cache) reviews=- session=? mode=week ua=desktop-chrome-155 jar=memory", line)
    }

    @Test fun `no reply is none`() {
        assertEquals("none", GoogleStanding.photoText(0, hasMore = false, answered = false, cached = false))
        assertEquals("none", GoogleStanding.reviewText(-1, limited = false, cached = false))
        assertEquals("other", GoogleStanding.uaFamily("curl/8"))
    }
}
