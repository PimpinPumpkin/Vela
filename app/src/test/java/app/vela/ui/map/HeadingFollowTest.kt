package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The locate taps, the compass smoothing and the "turn the map only when it shows" gate of heading follow. */
class HeadingFollowTest {
    @Test fun locateTapsGoCenterThenHeadingThenBack() {
        assertEquals(HeadingFollowMath.Tap.CENTER, HeadingFollowMath.tap(following = false, heading = false))
        assertEquals(HeadingFollowMath.Tap.ENTER_HEADING, HeadingFollowMath.tap(following = true, heading = false))
        assertEquals(HeadingFollowMath.Tap.LEAVE_HEADING, HeadingFollowMath.tap(following = true, heading = true))
        // A panned map is away from you whatever the heading flag says: the tap centers.
        assertEquals(HeadingFollowMath.Tap.CENTER, HeadingFollowMath.tap(following = false, heading = true))
        // "Keep north up", or a phone with no compass: every tap centers.
        assertEquals(HeadingFollowMath.Tap.CENTER, HeadingFollowMath.tap(following = true, heading = false, canTurn = false))
        assertEquals(LocateMode.Away, locateMode(following = false, heading = true))
        assertEquals(LocateMode.Centered, locateMode(following = true, heading = false))
        assertEquals(LocateMode.Heading, locateMode(following = true, heading = true))
    }

    @Test fun aTurnByTheFingersEndsTheHeadingAndSaysSoOnce() {
        HeadingFollow.on.value = true
        HeadingFollow.leaveByTurn()
        assertFalse(HeadingFollow.on.value)
        assertTrue(HeadingFollow.takeTurned())
        assertFalse(HeadingFollow.takeTurned())
        HeadingFollow.leaveByTurn()
        assertFalse("nothing to end", HeadingFollow.takeTurned())
    }

    @Test fun smoothingTakesTheShortWayRoundTheNorthSeam() {
        val a = HeadingFollowMath.smooth(350f, 10f, 0.05f)
        assertTrue("moved toward 10 across 0, got $a", a > 350f || a < 10f)
        assertTrue(a > 350f || a < 5f)
        assertEquals(42f, HeadingFollowMath.smooth(Float.NaN, 42f, 0.05f), 0f)
    }

    @Test fun smoothingDoesNotDependOnTheEventRate() {
        var slow = 0f
        repeat(10) { slow = HeadingFollowMath.smooth(slow, 90f, 0.1f) }
        var fast = 0f
        repeat(50) { fast = HeadingFollowMath.smooth(fast, 90f, 0.02f) }
        assertEquals(slow, fast, 0.5f)
    }

    @Test fun aStillCompassWritesNothingAndATurnRunsToTheEnd() {
        assertFalse(HeadingFollowMath.turning(0.3, wasTurning = false))
        assertTrue(HeadingFollowMath.turning(0.9, wasTurning = false))
        assertTrue("a started turn keeps going below the start limit", HeadingFollowMath.turning(0.3, wasTurning = true))
        assertFalse(HeadingFollowMath.turning(0.05, wasTurning = true))
        assertTrue(HeadingFollowMath.turning(-2.0, wasTurning = false))
    }

    @Test fun deltaIsTheSignedShortestTurn() {
        assertEquals(20.0, HeadingFollowMath.delta(350.0, 10.0), 1e-9)
        assertEquals(-20.0, HeadingFollowMath.delta(10.0, 350.0), 1e-9)
    }
}
