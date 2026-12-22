package app.vela.ui.map.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarDrawSchedulerTest {
    /** Plays the view's side of the contract and counts what the scheduler asked for. */
    private class Sim(val s: CarDrawScheduler = CarDrawScheduler()) {
        var callbacks = 0   // vsync callbacks posted
        var draws = 0       // draws posted
        var animating = false

        fun pose() { if (s.wake()) callbacks++ }
        /** One display frame: the vsync callback, then (if posted) the draw on the GL thread. */
        fun vsync() {
            if (s.onVsync()) {
                draws++
                if (s.settle(animating)) callbacks++
            }
        }
    }

    @Test fun nothingDrawsWhileIdle() {
        val sim = Sim()
        repeat(10) { sim.vsync() }
        assertEquals(0, sim.draws)
        assertEquals(0, sim.callbacks)
    }

    @Test fun aPoseSetBetweenFramesDrawsOnTheNextFrame() {
        val sim = Sim()
        sim.pose()
        assertEquals(0, sim.draws)
        sim.vsync()
        assertEquals(1, sim.draws)
        sim.vsync()
        assertEquals(1, sim.draws)
    }

    @Test fun threePoseSetsInOneFrameDrawOnce() {
        val sim = Sim()
        sim.pose(); sim.pose(); sim.pose()
        assertEquals(1, sim.callbacks)
        sim.vsync()
        assertEquals(1, sim.draws)
        sim.vsync()
        assertEquals(1, sim.draws)
    }

    @Test fun aMovingCarDrawsExactlyOncePerFrameWhateverTheNumberOfPoseSets() {
        val sim = Sim()
        sim.animating = true
        sim.pose()
        repeat(120) {
            sim.pose() // the pose changes in the frame's draw phase
            sim.vsync()
        }
        assertEquals(120, sim.draws)
    }

    @Test fun anAnimatingCarKeepsDrawingWithNoNewPoseAndStopsWhenMotionEnds() {
        val sim = Sim()
        sim.animating = true
        sim.pose()
        repeat(5) { sim.vsync() }
        assertEquals(5, sim.draws)
        sim.animating = false
        sim.vsync() // the last animated frame still draws, then settles
        assertEquals(6, sim.draws)
        repeat(5) { sim.vsync() }
        assertEquals(6, sim.draws)
    }

    @Test fun aSkippedDrawSettlesWithoutReArming() {
        val s = CarDrawScheduler()
        assertTrue(s.wake())
        assertTrue(s.onVsync())
        assertFalse(s.settle(false))
        assertFalse(s.onVsync())
    }

    @Test fun aWakeAfterTheVsyncAsksForANewCallback() {
        val s = CarDrawScheduler()
        s.wake()
        s.onVsync()
        assertTrue(s.wake())
        assertFalse(s.wake())
    }

    @Test fun resetDropsEverythingPending() {
        val s = CarDrawScheduler()
        s.wake()
        s.reset()
        assertFalse(s.onVsync())
        assertTrue(s.wake())
    }
}
