package app.vela.ui

import app.vela.ui.DisplayRefresh.Mode
import app.vela.ui.DisplayRefresh.Vote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure mode-selection and release rules for the display refresh-rate vote ([DisplayRefresh]). */
class DisplayRefreshTest {
    private val cur60 = Mode(id = 1, width = 1080, height = 2400, refreshRate = 60f)
    private val fast120 = Mode(id = 2, width = 1080, height = 2400, refreshRate = 120f)
    private val otherRes144 = Mode(id = 3, width = 720, height = 1600, refreshRate = 144f)

    @Test fun picksFastestModeAtCurrentResolutionOnly() {
        val picked = DisplayRefresh.pickFastestSameRes(cur60, listOf(cur60, fast120, otherRes144))
        assertEquals(fast120, picked)
    }

    @Test fun fallsBackToCurrentWhenNoSupportedModeMatches() {
        assertEquals(cur60, DisplayRefresh.pickFastestSameRes(cur60, listOf(otherRes144)))
        assertEquals(cur60, DisplayRefresh.pickFastestSameRes(cur60, emptyList()))
    }

    @Test fun voteRequestsFastestModeWhenHighAndClearsWhenLow() {
        assertEquals(Vote(2, 120f), DisplayRefresh.voteFor(true, cur60, listOf(cur60, fast120, otherRes144)))
        assertEquals(DisplayRefresh.SYSTEM_DEFAULT, DisplayRefresh.voteFor(false, cur60, listOf(cur60, fast120)))
    }

    @Test fun wantHighReleasesVoteWhenDisabledOrDuringHotDrive() {
        assertTrue(DisplayRefresh.wantHigh(enabled = true, driving = false, hot = false))
        assertTrue(DisplayRefresh.wantHigh(enabled = true, driving = true, hot = false))
        // HeatCap caps drives only, so browsing stays eligible.
        assertTrue(DisplayRefresh.wantHigh(enabled = true, driving = false, hot = true))
        assertFalse(DisplayRefresh.wantHigh(enabled = true, driving = true, hot = true))
        assertFalse(DisplayRefresh.wantHigh(enabled = false, driving = false, hot = false))
    }
}
