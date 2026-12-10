package app.vela.ui

import app.vela.ui.AutoUpdate.Step
import app.vela.ui.AutoUpdate.Tries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What an automatic update pass does with one installed file (issue #1105). */
class AutoUpdateTest {
    private val day = 24 * 60 * 60 * 1000L
    private val now = 100 * day

    @Test fun aPatchFromTheInstalledRevisionIsTakenOnAnyNetwork() {
        assertEquals(Step.PATCH, AutoUpdate.step(20261101, 20261128, 20261101, unmetered = true))
        assertEquals(Step.PATCH, AutoUpdate.step(20261101, 20261128, 20261101, unmetered = false))
    }

    @Test fun noPatchOnAnUnmeteredNetworkDownloadsTheWholeFile() {
        assertEquals(Step.WHOLE, AutoUpdate.step(20261101, 20261128, null, unmetered = true))
    }

    @Test fun noPatchOnAMeteredNetworkWaitsForWifi() {
        assertEquals(Step.WAIT_FOR_WIFI, AutoUpdate.step(20261101, 20261128, null, unmetered = false))
    }

    @Test fun aPatchFromAnotherRevisionCountsAsNoPatch() {
        // Two bakes behind: the published patch starts from the bake in between.
        assertEquals(Step.WHOLE, AutoUpdate.step(20261001, 20261128, 20261101, unmetered = true))
        assertEquals(Step.WAIT_FOR_WIFI, AutoUpdate.step(20261001, 20261128, 20261101, unmetered = false))
    }

    @Test fun anUpToDateFileIsLeftAlone() {
        assertEquals(Step.NONE, AutoUpdate.step(20261128, 20261128, null, unmetered = true))
        assertEquals(Step.NONE, AutoUpdate.step(20261128, 20261128, 20261101, unmetered = true))
        assertEquals(Step.NONE, AutoUpdate.step(20261128, 20261101, null, unmetered = true))
    }

    @Test fun aFailedWholeDownloadWaitsADayThenLongerUpToAWeek() {
        val rev = 20261128
        assertEquals(Step.HELD, AutoUpdate.step(20261101, rev, null, true, Tries(rev, 1, now - day + 1), now))
        assertEquals(Step.WHOLE, AutoUpdate.step(20261101, rev, null, true, Tries(rev, 1, now - day), now))
        assertEquals(Step.HELD, AutoUpdate.step(20261101, rev, null, true, Tries(rev, 2, now - day), now))
        assertEquals(Step.WHOLE, AutoUpdate.step(20261101, rev, null, true, Tries(rev, 2, now - 2 * day), now))
        assertEquals(Step.HELD, AutoUpdate.step(20261101, rev, null, true, Tries(rev, 3, now - 3 * day), now))
        assertEquals(Step.HELD, AutoUpdate.step(20261101, rev, null, true, Tries(rev, 9, now - 6 * day), now))
        assertEquals(Step.WHOLE, AutoUpdate.step(20261101, rev, null, true, Tries(rev, 9, now - 7 * day), now))
        assertEquals(listOf(0L, day, 2 * day, 4 * day, 7 * day, 7 * day), (0..5).map { AutoUpdate.retryAfterMs(it) })
    }

    @Test fun failuresOfAnOlderRevisionDoNotHoldANewerOne() {
        val tries = Tries(20261101, 5, now)
        assertEquals(Step.WHOLE, AutoUpdate.step(20261001, 20261128, null, true, tries, now))
        assertEquals(1, AutoUpdate.nextTries(tries, 20261128))
        assertEquals(6, AutoUpdate.nextTries(tries, 20261101))
        assertEquals(1, AutoUpdate.nextTries(null, 20261128))
    }

    @Test fun failuresDoNotHoldAPatch() {
        val rev = 20261128
        assertEquals(Step.PATCH, AutoUpdate.step(20261101, rev, 20261101, true, Tries(rev, 3, now), now))
    }

    @Test fun aWholeDownloadNeedsRoomForTheFileAndAMargin() {
        val mb = 1024L * 1024
        assertTrue(AutoUpdate.hasRoom(130 * mb, 100.0))
        assertFalse(AutoUpdate.hasRoom(129 * mb, 100.0))
    }
}
