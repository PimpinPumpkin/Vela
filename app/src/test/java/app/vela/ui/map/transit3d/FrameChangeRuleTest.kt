package app.vela.ui.map.transit3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameChangeRuleTest {
    private val r = FrameChangeRule(0.75, 1.0)

    @Test fun moveBelowThresholdSkips() = assertFalse(r.moved(0.7 * 0.5, 0.5))

    @Test fun moveAboveThresholdDraws() = assertTrue(r.moved(0.8 * 0.5, 0.5))

    @Test fun headingUnderOneDegreeSkips() = assertFalse(r.turned(90.0, 90.9))

    @Test fun headingOneDegreeDraws() = assertTrue(r.turned(90.0, 91.0))

    @Test fun headingWrapsAroundNorth() {
        assertFalse(r.turned(359.5, 0.2))
        assertTrue(r.turned(359.0, 1.5))
    }

    @Test fun unknownHeadingDraws() {
        assertTrue(r.turned(Double.NaN, 10.0))
        assertTrue(r.turned(10.0, Double.NaN))
    }
}

class CapRestTest {
    @Test fun stillCameraRestsThroughTheCapWait() = assertEquals(29L, CapRule.restAfterDraw(30.0, 1000.0, 0L, 4.0, 6L))

    @Test fun movingCameraKeepsTheMoveRule() = assertEquals(0L, CapRule.restAfterDraw(30.0, 100.0, 0L, 4.0, 6L))

    @Test fun noCapKeepsTheMoveRule() = assertEquals(12L, CapRule.restAfterDraw(0.0, 1000.0, 12L, 4.0, 6L))

    @Test fun aLongerMoveRestWins() = assertEquals(45L, CapRule.restAfterDraw(30.0, 1000.0, 45L, 4.0, 6L))

    @Test fun stopStaysStop() = assertEquals(-1L, CapRule.restAfterDraw(30.0, 1000.0, -1L, 4.0, 6L))
}

class FrameGateTest {
    @Test
    fun `the frame cap never applies while the camera moves or within 250 ms of it`() {
        for (since in listOf(0.0, 5.0, 16.0)) for (drawn in listOf(1.0, 8.0, 30.0)) {
            assertEquals("moving $since/$drawn", 0.0, CapRule.waitMs(30.0, since, drawn), 0.0)
        }
        assertEquals(0.0, CapRule.waitMs(30.0, 249.0, 4.0), 0.0) // still, but not for 250 ms yet
        assertEquals(1000.0 / 30.0 - 4.0, CapRule.waitMs(30.0, 260.0, 4.0), 1e-9) // still long enough: capped
        assertEquals(0.0, CapRule.waitMs(30.0, 5000.0, 40.0), 0.0) // a cap interval already passed
        assertEquals(0.0, CapRule.waitMs(0.0, 5000.0, 1.0), 0.0) // no cap
    }

    @Test
    fun `many marks within one display frame give one draw`() {
        val g = FrameGate()
        var draws = 0
        for (vsync in 0 until 10) for (mark in 0 until 5) if (g.tryDraw(vsync * 16_666_667L)) draws++
        assertEquals(10, draws)
    }
}
