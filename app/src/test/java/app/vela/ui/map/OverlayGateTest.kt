package app.vela.ui.map

import app.vela.ui.map.OverlayGate.Companion.BUSY_GAP_MS
import app.vela.ui.map.OverlayGate.Companion.MIN_GAP_MS
import app.vela.ui.map.OverlayGate.Companion.MOVING_GAP_MS
import app.vela.ui.map.OverlayGate.Companion.PROBE
import app.vela.ui.map.OverlayGate.Companion.SKIP
import app.vela.ui.map.OverlayGate.Companion.SLOW_PROBE_MS
import app.vela.ui.map.OverlayGate.Companion.STILL_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayGateTest {
    private val still = 10_000L // ms since the camera moved: at rest

    @Test
    fun aNewViewProbesAtOnce() {
        assertEquals(PROBE, OverlayGate().decide(5_000, "a", "", dirty = false, nav = false, sinceMoveMs = 0))
    }

    @Test
    fun theGapCountsFromTheEndOfARun() {
        // A run whose probes waited long on the render thread: started at 0, ended at 3 s.
        val g = OverlayGate()
        g.started(0)
        g.ended(3_000)
        val wait = g.decide(3_100, "b", "a", dirty = true, nav = false, sinceMoveMs = still)
        assertEquals(MIN_GAP_MS - 100, wait)
        assertEquals(PROBE, g.decide(3_000 + MIN_GAP_MS, "b", "a", dirty = true, nav = false, sinceMoveMs = still))
    }

    @Test
    fun aSlowProbeStopsTheRunAndTheNextWaitsTheBusyGap() {
        val g = OverlayGate()
        g.started(0)
        assertTrue(g.probed(16, SLOW_PROBE_MS, SLOW_PROBE_MS))
        assertFalse(g.probed(400, 300, SLOW_PROBE_MS))
        assertFalse(g.running)
        assertEquals(400 + BUSY_GAP_MS - 2_000, g.decide(2_000, "b", "", dirty = true, nav = false, sinceMoveMs = still))
        assertEquals(PROBE, g.decide(400 + BUSY_GAP_MS, "b", "", dirty = true, nav = false, sinceMoveMs = still))
    }

    @Test
    fun aFrameOwedTooLongWhileTheCameraMovesMeansTheRenderThreadIsBehind() {
        // Following at the display's rate: moved this frame, the last frame 16 ms ago.
        assertFalse(OverlayGate.renderBehind(nowMs = 10_005, lastMoveMs = 10_000, lastFrameMs = 9_990))
        // A frame owed for 300 ms while the camera keeps moving.
        assertTrue(OverlayGate.renderBehind(nowMs = 10_010, lastMoveMs = 10_000, lastFrameMs = 9_710))
        // Moved after the last frame, but that frame is recent.
        assertFalse(OverlayGate.renderBehind(nowMs = 10_100, lastMoveMs = 10_000, lastFrameMs = 9_990))
        // A camera at rest never counts: a move that drew nothing cannot hold the gate shut.
        assertFalse(OverlayGate.renderBehind(nowMs = 20_000, lastMoveMs = 10_000, lastFrameMs = 5_000))
        // No frame yet while the camera moves: behind.
        assertTrue(OverlayGate.renderBehind(nowMs = 1_500, lastMoveMs = 1_400, lastFrameMs = 0))
    }

    @Test
    fun aRunInFlightIsNotAskedAgain() {
        val g = OverlayGate()
        g.started(0)
        assertEquals(SKIP, g.decide(50_000, "b", "a", dirty = true, nav = false, sinceMoveMs = still))
    }

    @Test
    fun theSameViewWithNothingNewRenderedIsSkipped() {
        val g = OverlayGate()
        assertEquals(SKIP, g.decide(50_000, "a", "a", dirty = false, nav = false, sinceMoveMs = still))
    }

    @Test
    fun aStillCameraAsksAgainOnceTilesLanded() {
        // Tiles that arrive after the camera stopped can change the verdict.
        val g = OverlayGate()
        g.started(0); g.ended(200)
        assertEquals(PROBE, g.decide(200 + MIN_GAP_MS, "a", "a", dirty = true, nav = false, sinceMoveMs = still))
    }

    @Test
    fun aMovingCameraAsksAboutItsCellOnlyAtTheMovingPace() {
        val g = OverlayGate()
        g.started(0); g.ended(200)
        // Moved 300 ms ago: ask again once it has been still for STILL_MS.
        assertEquals(STILL_MS - 300, g.decide(2_000, "a", "a", dirty = true, nav = false, sinceMoveMs = 300))
        // Moving and about to be asked by the pace before it could be still.
        assertEquals(MOVING_GAP_MS - 3_800, g.decide(3_800, "a", "a", dirty = true, nav = false, sinceMoveMs = 0))
        // Still moving later on: at most MOVING_GAP_MS after the last run began.
        assertEquals(PROBE, g.decide(MOVING_GAP_MS, "a", "a", dirty = true, nav = false, sinceMoveMs = 0))
        // A new cell is a new view: only the floor applies.
        assertEquals(PROBE, g.decide(200 + MIN_GAP_MS, "b", "a", dirty = true, nav = false, sinceMoveMs = 0))
    }

    @Test
    fun aDriveAsksOncePerCell() {
        val g = OverlayGate()
        g.started(0); g.ended(200)
        assertEquals(SKIP, g.decide(60_000, "a", "a", dirty = true, nav = true, sinceMoveMs = 0))
        assertEquals(PROBE, g.decide(60_000, "b", "a", dirty = true, nav = true, sinceMoveMs = 0))
    }

    /** The view's use of the gate, frame by frame, under a camera that follows a fix: a render
     *  finishes every frame and asks, a run makes one probe a frame, and each probe holds the
     *  main thread [probeMs]. A new cell every [cellMs]. */
    private class Follow(val probeMs: Long, val cellMs: Long = Long.MAX_VALUE, val nav: Boolean = false) {
        var probes = 0
        var waitedMs = 0L
        var runs = 0

        fun play(forMs: Long) {
            val g = OverlayGate()
            var t = 0L
            var lastKey = ""
            var dirty: Boolean
            var idx = 0
            while (t < forMs) {
                val key = "cell${t / cellMs}"
                if (g.running) {
                    t += probeMs; probes++; waitedMs += probeMs
                    if (!g.probed(t, probeMs, SLOW_PROBE_MS)) lastKey = ""
                    else if (++idx == 12) g.ended(t)
                } else {
                    dirty = true
                    if (g.decide(t, key, lastKey, dirty, nav, sinceMoveMs = 0) == PROBE) {
                        lastKey = key; idx = 0; runs++
                        g.started(t)
                    }
                }
                t += 16
            }
        }
    }

    @Test
    fun aBusyRenderThreadCannotHoldTheMainThreadFrameAfterFrame() {
        // Every probe waits 300 ms (a map shown again under load): the runs used to chain, one
        // blocking probe a frame for as long as the camera followed.
        val f = Follow(probeMs = 300, cellMs = 30_000).apply { play(120_000) }
        assertTrue("main thread held ${f.waitedMs} ms of 120 s", f.waitedMs < 120_000 / 20)
    }

    @Test
    fun aFollowCameraProbesItsCellAtTheMovingPace() {
        // Quick probes, one cell for a minute: about one run per MOVING_GAP_MS, not one per gap.
        val f = Follow(probeMs = 4).apply { play(60_000) }
        assertTrue("${f.runs} runs in 60 s", f.runs <= 60_000 / MOVING_GAP_MS + 1)
        assertEquals(f.runs * 12, f.probes)
    }

    @Test
    fun aFollowCameraStillProbesEachNewCell() {
        val f = Follow(probeMs = 4, cellMs = 20_000).apply { play(60_000) }
        assertTrue("${f.runs} runs over three cells", f.runs >= 3)
    }

    @Test
    fun aStillMapThatOnlyRedrawsIsJudgedOnceItsTilesLand() {
        // Tiles load for the first half second; after that the puck redraws the map every frame,
        // and every redraw ends in a render-idle event.
        val g = OverlayGate()
        var t = 0L; var lastKey = ""; var dirty = true; var idx = 0; var runs = 0
        while (t < 60_000) {
            val fully = t > 500
            g.frame(fully)
            if (g.running) {
                if (++idx == 12) g.ended(t)
            } else if (t == 0L || fully) {
                if (fully && g.tilesLanded()) dirty = true
                if (g.decide(t, "a", lastKey, dirty, nav = false, sinceMoveMs = 60_000) == PROBE) {
                    lastKey = "a"; dirty = false; idx = 0; runs++
                    g.started(t)
                }
            }
            t += 16
        }
        // The first verdict, and one more once the tiles had landed.
        assertEquals(2, runs)
    }

    @Test
    fun tilesLandedOnlyAfterAFrameThatWasStillLoading() {
        val g = OverlayGate()
        g.frame(fully = true)
        assertFalse(g.tilesLanded())
        g.frame(fully = false); g.frame(fully = true)
        assertTrue(g.tilesLanded())
        assertFalse(g.tilesLanded())
    }

    @Test
    fun aDriveProbesOncePerCellWhateverRenders() {
        val f = Follow(probeMs = 4, cellMs = 20_000, nav = true).apply { play(60_000) }
        assertEquals(3, f.runs)
    }
}
