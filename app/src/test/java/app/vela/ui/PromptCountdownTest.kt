package app.vela.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PromptCountdownTest {
    @Test fun aSweepingRingShowsTheTimeAsItIs() {
        assertEquals(10_000L, PromptCountdown.shownMs(10_000L, stepped = false))
        assertEquals(9_983L, PromptCountdown.shownMs(9_983L, stepped = false))
        assertEquals(1L, PromptCountdown.shownMs(1L, stepped = false))
        assertEquals(0L, PromptCountdown.shownMs(0L, stepped = false))
        assertEquals(0L, PromptCountdown.shownMs(-5L, stepped = false))
    }

    // With "Remove animations" on the ring moves once a second: full for the first second, a
    // tenth for the last, empty at zero.
    @Test fun aSteppingRingRoundsUpToTheWholeSecond() {
        assertEquals(10_000L, PromptCountdown.shownMs(10_000L, stepped = true))
        assertEquals(10_000L, PromptCountdown.shownMs(9_001L, stepped = true))
        assertEquals(9_000L, PromptCountdown.shownMs(9_000L, stepped = true))
        assertEquals(1_000L, PromptCountdown.shownMs(1L, stepped = true))
        assertEquals(0L, PromptCountdown.shownMs(0L, stepped = true))
    }

    @Test fun theLabelNeverSaysZeroBeforeThePromptGoes() {
        assertEquals(10, PromptCountdown.secondsLeft(10_000L))
        assertEquals(10, PromptCountdown.secondsLeft(9_001L))
        assertEquals(9, PromptCountdown.secondsLeft(9_000L))
        assertEquals(1, PromptCountdown.secondsLeft(1L))
        assertEquals(0, PromptCountdown.secondsLeft(0L))
    }

    // What the ring and the pill's shading draw: the shown time over the total.
    @Test fun theFractionLeftIsTheShownTimeOverTheTotal() {
        val c = PromptCountdown(10_000L)
        assertEquals(1f, c.fractionLeft(), 0f)
        c.shown.longValue = 2_500L
        assertEquals(0.25f, c.fractionLeft(), 1e-6f)
        c.shown.longValue = 0L
        assertEquals(0f, c.fractionLeft(), 0f)
    }

    @Test fun aClockStartsFull() {
        val c = PromptCountdown(15_000L)
        assertEquals(15_000L, c.leftMs)
        assertEquals(15_000L, c.shown.longValue)
    }

    // The wait at a stop is timed by the drive: a card drawn 12 s into a 30 s wait starts with
    // 18 s left, and one drawn after the time is up still gets its first frame to time out.
    @Test fun aClockTimedElsewhereStartsWithWhatIsLeft() {
        assertEquals(18_000L, PromptCountdown.startLeftMs(30_000L, 12_000L))
        assertEquals(30_000L, PromptCountdown.startLeftMs(30_000L, 0L))
        assertEquals(30_000L, PromptCountdown.startLeftMs(30_000L, -500L))
        assertEquals(1L, PromptCountdown.startLeftMs(30_000L, 45_000L))
        val c = PromptCountdown(30_000L, 18_000L)
        assertEquals(0.6f, c.fractionLeft(), 1e-6f)
        assertEquals(18_000L, c.leftMs)
    }
}
