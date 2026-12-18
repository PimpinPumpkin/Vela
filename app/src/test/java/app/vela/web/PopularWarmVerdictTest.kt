package app.vela.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The persisted warm verdict's pure decision: (stored verdict, its age, session id now vs
 * stored) -> run the home-page comparison again or not, and which warm to use.
 */
class PopularWarmVerdictTest {
    private val day = 24L * 3600_000
    private val session = 1_796_000_000_000L
    private val now = session + 3600_000L

    private fun stored(useBlank: Boolean, checkedAtMs: Long, sessionStarted: Long) =
        PopularWarmVerdict.Stored(useBlank, checkedAtMs, sessionStarted)

    @Test fun `a week is seven days`() {
        assertEquals(7 * day, PopularWarmVerdict.WEEK_MS)
    }

    @Test fun `no stored verdict runs the comparison`() {
        assertTrue(PopularWarmVerdict.shouldRecheck(null, now, session))
    }

    @Test fun `a fresh same-session blank verdict skips the comparison and keeps the blank warm`() {
        val s = stored(useBlank = true, checkedAtMs = now - day, sessionStarted = session)
        assertFalse(PopularWarmVerdict.shouldRecheck(s, now, session))
        assertTrue(s.useBlank)
    }

    @Test fun `a fresh same-session home verdict skips the comparison and keeps the home warm`() {
        val s = stored(useBlank = false, checkedAtMs = now - day, sessionStarted = session)
        assertFalse(PopularWarmVerdict.shouldRecheck(s, now, session))
        assertFalse(s.useBlank)
    }

    @Test fun `a verdict a week old runs the comparison again`() {
        val s = stored(useBlank = true, checkedAtMs = now - PopularWarmVerdict.WEEK_MS, sessionStarted = session)
        assertTrue(PopularWarmVerdict.shouldRecheck(s, now, session))
    }

    @Test fun `a verdict just under a week old does not`() {
        val s = stored(useBlank = true, checkedAtMs = now - PopularWarmVerdict.WEEK_MS + 1L, sessionStarted = session)
        assertFalse(PopularWarmVerdict.shouldRecheck(s, now, session))
    }

    @Test fun `a rotated session re-checks even when the verdict is fresh`() {
        val s = stored(useBlank = true, checkedAtMs = now - 1000L, sessionStarted = session - day)
        assertTrue(PopularWarmVerdict.shouldRecheck(s, now, session))
    }

    @Test fun `a clock moved back keeps the verdict instead of re-checking`() {
        val s = stored(useBlank = true, checkedAtMs = now + 3600_000L, sessionStarted = session)
        assertFalse(PopularWarmVerdict.shouldRecheck(s, now, session))
    }

    @Test fun `same process session rotation makes the comparison due again`() {
        // The verdict latched in this process for S1; S2 starts while the process keeps running.
        val latched = stored(useBlank = true, checkedAtMs = now - 1000L, sessionStarted = session)
        assertFalse(PopularWarmVerdict.shouldRecheck(latched, now, session))
        assertTrue(PopularWarmVerdict.shouldRecheck(latched, now + 1000L, session + 1L))
    }

    @Test fun `same process seventh day makes the comparison due again`() {
        // Same latched verdict, same session: fresh now, then the 7-day age passes mid-process.
        val latched = stored(useBlank = false, checkedAtMs = now, sessionStarted = session)
        assertFalse(PopularWarmVerdict.shouldRecheck(latched, now + PopularWarmVerdict.WEEK_MS - 1L, session))
        assertTrue(PopularWarmVerdict.shouldRecheck(latched, now + PopularWarmVerdict.WEEK_MS, session))
    }

    @Test fun `same process nothing changed stays not due`() {
        val latched = stored(useBlank = true, checkedAtMs = now - day, sessionStarted = session)
        assertFalse(PopularWarmVerdict.shouldRecheck(latched, now, session))
        assertFalse(PopularWarmVerdict.shouldRecheck(latched, now + 3600_000L, session))
    }
}
