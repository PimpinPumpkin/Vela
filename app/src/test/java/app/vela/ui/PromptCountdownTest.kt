package app.vela.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    // The pills of the timed prompts, Vela light and dark: the shade is 1.6:1 off the pill and the
    // label keeps 4.5:1 on it.
    @Test fun theTimeLeftShadeIsVisibleAndKeepsTheLabelReadable() {
        val pills = listOf(
            Color(20, 133, 122) to Color.White, // Switch, light
            Color(79, 179, 166) to Color(0xFF003730), // Switch, dark
            Color(232, 232, 233) to Color(0xFF202124), // Dismiss on the white heads-up card
            Color(41, 41, 42) to Color(0xFFE8EAED), // Dismiss on the dark heads-up card
            Color(185, 213, 207) to Color(0xFF06201C), // Dismiss on the light faster-route card
            Color(64, 103, 97) to Color(0xFFCDE9E3), // Dismiss on the dark faster-route card
        )
        for ((pill, label) in pills) {
            val shade = timerShade(pill, label)
            assertTrue("$pill shade ${contrast(shade, pill)}", contrast(shade, pill) >= 1.6f)
            assertTrue("$pill label ${contrast(label, shade)}", contrast(label, shade) >= 4.5f)
        }
    }

    @Test fun theShadeMovesAPillAwayFromItsLabelWhenItCan() {
        val darkSwitch = Color(79, 179, 166)
        assertTrue(timerShade(darkSwitch, Color(0xFF003730)).luminance() > darkSwitch.luminance())
        val lightSwitch = Color(20, 133, 122)
        assertTrue(timerShade(lightSwitch, Color.White).luminance() < lightSwitch.luminance())
    }
}
