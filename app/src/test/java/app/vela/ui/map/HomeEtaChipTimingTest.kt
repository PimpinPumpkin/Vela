package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Why the Home chip took 30 s: a time that arrived after the slot's last 30 s tick read as from the future and stayed hidden. */
class HomeEtaChipTimingTest {
    private val home = LatLng(38.5816, -121.4944)
    private val here = LatLng(38.5449, -121.7405)

    @Test fun aResultNewerThanTheTickWasHiddenAndIsShownWithTheFixedClock() {
        val tick = 1_000L
        val r = HomeEtaResult(1_500.0, here, home, atMs = 3_600L)
        assertFalse(homeEtaChipShown(r, home, here, tick))
        assertTrue(homeEtaChipShown(r, home, here, homeEtaChipClock(tick, r)))
    }

    @Test fun theClockNeverRunsBackwardsAndStaleStillExpires() {
        val r = HomeEtaResult(1_500.0, here, home, atMs = 1_000L)
        assertEquals(10_000L, homeEtaChipClock(10_000L, r))
        assertEquals(10_000L, homeEtaChipClock(10_000L, null))
        assertFalse(homeEtaChipShown(r, home, here, homeEtaChipClock(1_000L + HomeEtaRules.FRESH_MS, r)))
    }

    @Test fun theDriverLooksEverySecondUntilTheFirstFix() {
        assertEquals(1_000L, homeEtaChipLookDelayMs(false, null))
        assertEquals(30_000L, homeEtaChipLookDelayMs(false, here))
        assertEquals(30_000L, homeEtaChipLookDelayMs(true, null))
    }

    @Test fun theTimingLineCarriesMillisecondsAndNoCoordinate() {
        val l = homeEtaChipTimingLine(2_040L, 1_610L, true)
        assertEquals("chip ask shownToAskMs=2040 askToAnswerMs=1610 answered=true", l)
        assertEquals("chip ask shownToAskMs=-1 askToAnswerMs=5 answered=false", homeEtaChipTimingLine(null, 5L, false))
    }
}
