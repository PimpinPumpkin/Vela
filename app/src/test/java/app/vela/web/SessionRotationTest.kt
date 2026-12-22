package app.vela.web

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A session lasts as long as the install unless a period is picked. */
class SessionRotationTest {
    private val day = 24L * 3600_000

    @Test fun `never is never due`() {
        assertFalse(SessionRotation.due(SessionRotation.NEVER, started = 1L, now = 1L + 3650 * day))
    }

    @Test fun `the other modes keep their periods`() {
        assertTrue(SessionRotation.due(SessionRotation.LAUNCH, started = 5L, now = 5L))
        assertFalse(SessionRotation.due(SessionRotation.DAY, started = 0L, now = day - 1))
        assertTrue(SessionRotation.due(SessionRotation.DAY, started = 0L, now = day))
        assertFalse(SessionRotation.due(SessionRotation.WEEK, started = 0L, now = 7 * day - 1))
        assertTrue(SessionRotation.due(SessionRotation.WEEK, started = 0L, now = 7 * day))
    }

    @Test fun `an unknown stored value never rotates`() {
        assertFalse(SessionRotation.due("fortnight", started = 0L, now = 400 * day))
    }
}
