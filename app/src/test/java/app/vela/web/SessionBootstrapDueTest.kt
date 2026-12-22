package app.vela.web

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Maps-page bootstrap: a day after a failed one, a week after one that loaded. */
class SessionBootstrapDueTest {
    private val hour = 3_600_000L

    @Test fun neverRunIsDue() = assertTrue(SessionBootstrap.due(1_000 * hour, 0L, false))

    @Test fun aFailedRunRetriesAfterADay() {
        assertFalse(SessionBootstrap.due(100 * hour + 23 * hour, 100 * hour, false))
        assertTrue(SessionBootstrap.due(100 * hour + 25 * hour, 100 * hour, false))
    }

    @Test fun aLoadedRunWaitsAWeek() {
        assertFalse(SessionBootstrap.due(100 * hour + 6 * 24 * hour, 100 * hour, true))
        assertTrue(SessionBootstrap.due(100 * hour + 7 * 24 * hour + hour, 100 * hour, true))
    }
}
