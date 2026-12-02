package app.vela.car

import app.vela.car.CarFollowPolicy.OVERVIEW_MS
import app.vela.car.CarFollowPolicy.RECENTER_MS
import app.vela.car.CarFollowPolicy.refollowDue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarFollowPolicyTest {
    private val t0 = 1_000_000L

    // With the old rule (overview never refollows) this fails at the last assertion.
    @Test fun `overview hands the camera back after a while`() {
        assertFalse(refollowDue(following = false, overview = true, nowMs = t0 + 1_000, lastPanMs = 0L, overviewSinceMs = t0))
        assertFalse(refollowDue(following = false, overview = true, nowMs = t0 + OVERVIEW_MS - 1, lastPanMs = 0L, overviewSinceMs = t0))
        assertTrue(refollowDue(following = false, overview = true, nowMs = t0 + OVERVIEW_MS, lastPanMs = 0L, overviewSinceMs = t0))
    }

    // An old pan must not cut a fresh overview short: lastPanMs is long past, the overview is new.
    @Test fun `an old pan does not end a fresh overview`() {
        assertFalse(refollowDue(following = false, overview = true, nowMs = t0 + 2_000, lastPanMs = 0L, overviewSinceMs = t0))
    }

    @Test fun `a pan recenters after its own delay`() {
        assertFalse(refollowDue(following = false, overview = false, nowMs = t0 + RECENTER_MS, lastPanMs = t0, overviewSinceMs = 0L))
        assertTrue(refollowDue(following = false, overview = false, nowMs = t0 + RECENTER_MS + 1, lastPanMs = t0, overviewSinceMs = 0L))
    }

    @Test fun `following already means nothing to do`() {
        assertFalse(refollowDue(following = true, overview = false, nowMs = t0 + 60_000, lastPanMs = 0L, overviewSinceMs = 0L))
    }
}
