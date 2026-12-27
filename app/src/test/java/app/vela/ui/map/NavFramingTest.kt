package app.vela.ui.map

import app.vela.core.model.destinationPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The drive camera's framing from the measured chrome ([NavFraming], [NavFramer]). Fixture: a
 *  1080 x 2340 px phone, 420 dpi (2.625) by default; its largest display size is 546 dpi (3.4125). */
class NavFramingTest {
    private val h = 2340.0
    private val w = 1080.0
    private val d0 = 2.625
    private val dLarge = 3.4125

    private fun puckFrac(f: NavFraming.Frame) = (1 + f.pad) / 2

    @Test fun `default size keeps the old frame`() {
        // Card bottom 250 dp, bar top 140 dp from the bottom, pill under the arrow 40 dp tall.
        val bottom = NavFraming.bottomEdge(w, d0, h - 140 * d0, false, 40 * d0, h - 236 * d0, 86 * d0, 101.0)
        val f = NavFraming.frame(h, d0, d0, 250 * d0, bottom, NavFraming.belowPuck(true, 40 * d0))
        assertEquals(NavFraming.DEFAULT_PAD, f.pad, 1e-9)
        assertEquals(0.0, f.zoomOffset, 1e-9)
    }

    @Test fun `the car stands where Google holds it, clear of the bottom chrome`() {
        val pad = NavFraming.seatPad(NavFraming.DEFAULT_PAD, 1379.0, 108.0, 1604.0)
        assertEquals(0.777, (1 + pad) / 2, 1e-9)
        // A bar that would cover the name pill holds the arrow higher; a frame already risen stays.
        assertEquals(1350.0 - 108.0 - NavFraming.SEAT_SLACK_PX, (1 + NavFraming.seatPad(NavFraming.DEFAULT_PAD, 1350.0, 108.0, 1604.0)) / 2 * 1604.0, 1e-9)
        assertEquals(0.3, NavFraming.seatPad(0.3, 1379.0, 108.0, 1604.0), 1e-9)
    }

    @Test fun `the camera looks down at a turn near, not at a far one, a ramp or at speed`() {
        assertTrue(NavFraming.nearTurn(true, 120.0, 11.0))
        assertFalse(NavFraming.nearTurn(true, 140.0, 11.0))
        assertFalse(NavFraming.nearTurn(false, 60.0, 11.0))
        assertFalse(NavFraming.nearTurn(true, 100.0, 27.8))
        assertFalse(NavFraming.nearTurn(true, Double.NaN, 5.0))
        // The step is done before the corner: held until the car is past it.
        assertTrue(NavFraming.throughTurn(340.0, 365.0, 11.0))
        assertTrue(NavFraming.throughTurn(370.0, 365.0, 11.0))
        assertFalse(NavFraming.throughTurn(380.0, 365.0, 11.0))
        assertFalse(NavFraming.throughTurn(340.0, 365.0, 27.8))
        assertFalse(NavFraming.throughTurn(100.0, 365.0, 11.0))
        assertFalse(NavFraming.throughTurn(100.0, Double.NaN, 11.0))
    }

    @Test fun `the camera aims ahead by the padding MapLibre is not given`() {
        assertEquals(0.0, NavFraming.leadMeters(0.3, 1604.0, 0.5, 1.75, 55.0), 0.0)
        assertEquals(0.34, NavFraming.appliedPad(NavFraming.SEAT_PAD), 1e-9)
        val flat = NavFraming.leadMeters(NavFraming.SEAT_PAD, 1604.0, 0.5, 1.75, 0.0)
        assertEquals(0.5 * 0.214 * 1.03 * 1604.0 * 0.5 / 1.75, flat, 1e-6)
        // Tilted, a screen row holds more ground.
        assertTrue(NavFraming.leadMeters(NavFraming.SEAT_PAD, 1604.0, 0.5, 1.75, 55.0) > flat)
    }

    @Test fun `north-up puts the arrow in the middle of the visible map`() {
        // Card bottom 250 dp, bar top 140 dp from the bottom: the middle is 54 percent down.
        val f = NavFraming.frame(h, d0, d0, 250 * d0, h - 140 * d0, NavFraming.belowPuck(true, 40 * d0), northUp = true)
        assertEquals((250 * d0 + h - 140 * d0) / 2 / h, puckFrac(f), 1e-9)
        assertEquals(0.0, f.zoomOffset, 1e-9)
        // With nothing measured it is the middle of the map, and never lower than heading-up.
        assertEquals(0.5, puckFrac(NavFraming.frame(h, d0, d0, 0.0, 0.0, 0.0, northUp = true)), 1e-9)
        assertTrue(puckFrac(NavFraming.frame(h, d0, d0, 1900.0, h, 0.0, northUp = true)) <= (1 + NavFraming.DEFAULT_PAD) / 2 + 1e-9)
    }

    @Test fun `a lane strip and a then tab at default size leave the zoom alone`() {
        val f = NavFraming.frame(h, d0, d0, 321 * d0, 0.0, 0.0)
        assertEquals(NavFraming.DEFAULT_PAD, f.pad, 1e-9)
        assertTrue("offset ${f.zoomOffset}", f.zoomOffset > -0.1)
    }

    @Test fun `large display size and text pull the zoom back`() {
        // The card capped at a third of the screen: about 257 dp from the top.
        val f = NavFraming.frame(h, dLarge, d0, 257 * dLarge, 0.0, 0.0)
        assertEquals(NavFraming.DEFAULT_PAD, f.pad, 1e-9)
        assertTrue("offset ${f.zoomOffset}", f.zoomOffset < -0.5 && f.zoomOffset > -1.0)
        // The card left at 45 percent of the screen: a bigger pull-back, within the bound.
        val big = NavFraming.frame(h, dLarge, d0, 0.455 * h, 0.0, 0.0)
        assertTrue(big.zoomOffset < f.zoomOffset)
        assertTrue(big.zoomOffset >= -NavFraming.MAX_ZOOM_OUT)
    }

    @Test fun `the arrow rises until the pill under it clears the bottom chrome`() {
        val barTop = 0.78 * h
        val pill = 60 * dLarge
        val below = NavFraming.belowPuck(true, pill)
        val f = NavFraming.frame(h, dLarge, d0, 257 * dLarge, barTop, below)
        val y = puckFrac(f) * h
        assertTrue("pad ${f.pad}", f.pad < NavFraming.DEFAULT_PAD)
        assertEquals(barTop - NavFraming.MARGIN_DP * dLarge, y + below, 1e-6)
    }

    @Test fun `the arrow never rises above its floor`() {
        val f = NavFraming.frame(h, dLarge, d0, 0.0, 0.5 * h, 300.0)
        assertEquals(NavFraming.MIN_PUCK_FRAC, puckFrac(f), 1e-9)
    }

    @Test fun `the speed box counts only once it reaches under the arrow`() {
        val barTop = h - 400
        val speedTop = h - 700
        // Default size: the box stays in the corner, the bar is the edge.
        assertEquals(barTop, NavFraming.bottomEdge(w, dLarge, barTop, false, 0.0, speedTop, 300.0, 101.0), 1e-9)
        // Large text: it reaches the arrow's column and becomes the edge.
        assertEquals(speedTop, NavFraming.bottomEdge(w, dLarge, barTop, false, 0.0, speedTop, 500.0, 101.0), 1e-9)
    }

    @Test fun `the pill above the bar raises the edge by its height and gap`() {
        val e = NavFraming.bottomEdge(w, d0, 2000.0, true, 100.0, 0.0, 0.0, 101.0)
        assertEquals(2000.0 - 100.0 - NavFraming.BAR_PILL_GAP_DP * d0, e, 1e-9)
        assertEquals(0.0, NavFraming.bottomEdge(w, d0, 0.0, true, 100.0, 0.0, 0.0, 101.0), 1e-9)
    }

    @Test fun `nothing measured is the old frame`() {
        val f = NavFraming.frame(h, d0, d0, 0.0, 0.0, 0.0)
        assertEquals(NavFraming.DEFAULT_PAD, f.pad, 1e-9)
        assertEquals(0.0, f.zoomOffset, 1e-9)
    }

    @Test fun `the pull-back ramps in and is bounded`() {
        assertEquals(0.0, NavFraming.zoomOffset(1.4), 1e-9)
        assertEquals(0.0, NavFraming.zoomOffset(NavFraming.DEAD_RATIO), 1e-9)
        val full = kotlin.math.ln(NavFraming.FULL_RATIO) / kotlin.math.ln(2.0)
        assertEquals(full, NavFraming.zoomOffset(NavFraming.FULL_RATIO), 1e-9)
        assertEquals(-NavFraming.MAX_ZOOM_OUT, NavFraming.zoomOffset(0.0), 1e-9)
        var last = 0.0
        var r = NavFraming.DEAD_RATIO
        while (r > 0.05) {
            val o = NavFraming.zoomOffset(r)
            assertTrue("not monotonic at $r", o <= last + 1e-12)
            last = o
            r -= 0.01
        }
    }

    @Test fun `the zoom floor holds at speed`() {
        assertEquals(17.5, NavFraming.zoom(18.5, -1.0), 1e-9)
        assertEquals(NavFraming.ZOOM_FLOOR, NavFraming.zoom(15.8, -1.0), 1e-9)
        // A speed zoom already under the floor (never today) is not pushed lower.
        assertEquals(15.2, NavFraming.zoom(15.2, -1.0), 1e-9)
        assertEquals(16.0, NavFraming.zoom(16.0, 0.0), 1e-9)
    }

    @Test fun `the framer adopts at once, then waits for the chrome to settle`() {
        val f = NavFramer()
        f.update(0, 2340, 3.4125f, 2.625f, 0f, 0f, 0f)
        assertEquals(NavFraming.DEFAULT_PAD, f.pad, 1e-9)
        assertEquals(0.0, f.zoomOffset, 1e-9)
        // Adopted at once: a different first frame lands on the first call.
        val g = NavFramer()
        assertTrue(g.update(0, 2340, 3.4125f, 2.625f, 1000f, 0f, 0f))
        // The card grows: nothing moves until it has held for SETTLE_MS.
        val top = (0.455 * 2340).toFloat()
        assertFalse(f.update(100, 2340, 3.4125f, 2.625f, top, 0f, 0f))
        assertFalse(f.update(100 + NavFraming.SETTLE_MS - 1, 2340, 3.4125f, 2.625f, top, 0f, 0f))
        assertTrue(f.update(100 + NavFraming.SETTLE_MS, 2340, 3.4125f, 2.625f, top, 0f, 0f))
        assertTrue(f.zoomOffset < 0.0)
    }

    @Test fun `the bottom a north-up turn is kept above is taken with the frame`() {
        val f = NavFramer()
        // Heading-up it is the frame's own bottom edge.
        f.update(0, 2340, 2.625f, 2.625f, 600f, 1950f, 200f)
        assertEquals(1950.0, f.chromeBottomPx, 1e-9)
        // North-up the arrow centers on the bar while the turn stays above the pill over it.
        f.update(10, 2340, 2.625f, 2.625f, 600f, 1970f, 200f, northUp = true, turnBottomPx = 1860f)
        assertEquals(1950.0, f.chromeBottomPx, 1e-9)
        assertTrue(f.update(10 + NavFraming.SETTLE_MS, 2340, 2.625f, 2.625f, 600f, 1970f, 200f, northUp = true, turnBottomPx = 1860f))
        assertEquals(1860.0, f.chromeBottomPx, 1e-9)
        // The pill moving onto the arrow changes only the turn's bottom, and it is still taken.
        f.update(1000, 2340, 2.625f, 2.625f, 600f, 1970f, 200f, northUp = true, turnBottomPx = 1970f)
        f.update(1000 + NavFraming.SETTLE_MS, 2340, 2.625f, 2.625f, 600f, 1970f, 200f, northUp = true, turnBottomPx = 1970f)
        assertEquals(1970.0, f.chromeBottomPx, 1e-9)
    }

    @Test fun `sub-dp jitter and a passing drag never move the frame`() {
        val f = NavFramer()
        f.update(0, 2340, 3.4125f, 2.625f, 800f, 1800f, 300f)
        val pad = f.pad
        val off = f.zoomOffset
        var t = 0L
        // Half a dp either way, every frame for two seconds.
        repeat(120) { i ->
            t += 16
            assertFalse(f.update(t, 2340, 3.4125f, 2.625f, 800f + if (i % 2 == 0) 1.5f else -1.5f, 1800f, 300f))
        }
        // The bar dragged up and let go within the settle window.
        for (k in 1..15) {
            t += 16
            assertFalse(f.update(t, 2340, 3.4125f, 2.625f, 800f, 1800f - k * 20f, 300f))
        }
        repeat(60) {
            t += 16
            assertFalse(f.update(t, 2340, 3.4125f, 2.625f, 800f, 1800f, 300f))
        }
        assertEquals(pad, f.pad, 0.0)
        assertEquals(off, f.zoomOffset, 0.0)
    }

    // ---- The north-up slide (#1138) ----

    private val here = app.vela.core.model.LatLng(38.54, -121.74)

    /** A framer taking the north-up frame and the slide's room on the ZoomToTurnTest fixture: the
     *  card at 230 dp, the bar 140 dp above the bottom, a 40 dp pill under the arrow. */
    private fun northUpFramer(): NavFramer {
        val f = NavFramer()
        val bar = (h - 140 * d0).toFloat()
        f.update(0, 2340, 2.625f, 2.625f, (230 * d0).toFloat(), bar, NavFraming.belowPuck(true, 40 * d0).toFloat(), northUp = true, turnBottomPx = bar)
        f.roomUpdate(
            0, (w / d0).toFloat(), (h / d0).toFloat(), 230f, (bar / d0).toFloat(), 0f, 0f, 0f, 0f,
            (NavFraming.ARROW_HALF_PX / d0 + NavFraming.MARGIN_DP).toFloat(),
            (NavFraming.belowPuck(true, 40 * d0) / d0 + NavFraming.MARGIN_DP).toFloat(), 0.0,
        )
        return f
    }

    @Test fun `the slide is solved again only for a new turn, a bearing past the dead band or new room`() {
        val f = northUpFramer()
        val dpx = d0.toFloat()
        try {
            NavTurnTarget.point = here.destinationPoint(1000.0, 0.0)
            f.slideTarget(dpx, on = true, hold = false, from = here, speedZoom = 15.8, mapHeightPx = 2340)
            // 1 km north: 160 dp down.
            assertEquals(0.0, f.slideTgtX, 1e-6)
            assertEquals(160 * d0, f.slideTgtY, 1e-6)
            // The arrow wandering 10 degrees off that bearing (GPS, the line) changes nothing.
            val wander = here.destinationPoint(1000.0 * Math.tan(Math.toRadians(10.0)), 270.0)
            f.slideTarget(dpx, true, false, wander, 15.8, 2340)
            assertEquals(0.0, f.slideTgtX, 1e-6)
            // Past the dead band (30 degrees) it is solved again, down and to the left.
            val off = here.destinationPoint(1000.0 * Math.tan(Math.toRadians(30.0)), 270.0)
            f.slideTarget(dpx, true, false, off, 15.8, 2340)
            assertTrue(f.slideTgtX < -50.0)
            // A pinch's zoom holds it, a new turn included.
            val held = f.slideTgtX
            NavTurnTarget.point = here.destinationPoint(1000.0, 90.0)
            f.slideTarget(dpx, true, true, here, 15.8, 2340)
            assertEquals(held, f.slideTgtX, 0.0)
            // Let go, the new turn (east) takes the arrow left.
            f.slideTarget(dpx, true, false, here, 15.8, 2340)
            assertEquals(-(w / d0 / 2 - NavFraming.SLIDE_BEHIND_DP) * d0, f.slideTgtX, 1e-3) // the room is held in float dp
            assertEquals(0.0, f.slideTgtY, 1e-6)
            // A near turn north that fits with the arrow in the middle: no slide.
            NavTurnTarget.point = here.destinationPoint(150.0, 0.0)
            f.slideTarget(dpx, true, false, here, 15.8, 2340)
            assertEquals(0.0, f.slideTgtX, 1e-9)
            assertEquals(0.0, f.slideTgtY, 1e-9)
            // A far turn north, then the car beside it near the end: the bearing swings past the
            // dead band, the turn fits in the middle by now, and the arrow holds where it is.
            NavTurnTarget.point = here.destinationPoint(1000.0, 0.0)
            f.slideTarget(dpx, true, false, here, 15.8, 2340)
            val far = f.slideTgtY
            val beside = NavTurnTarget.point!!.destinationPoint(60.0, 225.0)
            f.slideTarget(dpx, true, false, beside, 15.8, 2340)
            assertEquals(far, f.slideTgtY, 0.0)
            assertEquals(0.0, f.slideTgtX, 1e-6)
            // New room (the card grew), once it holds still, solves it again: the turn fits by now.
            f.roomUpdate(1000, (w / d0).toFloat(), (h / d0).toFloat(), 330f, ((h - 140 * d0) / d0).toFloat(), 0f, 0f, 0f, 0f, 46.5f, 71.6f, 0.0)
            f.slideTarget(dpx, true, false, beside, 15.8, 2340)
            assertEquals(far, f.slideTgtY, 0.0)
            f.roomUpdate(1000 + NavFraming.SETTLE_MS, (w / d0).toFloat(), (h / d0).toFloat(), 330f, ((h - 140 * d0) / d0).toFloat(), 0f, 0f, 0f, 0f, 46.5f, 71.6f, 0.0)
            f.slideTarget(dpx, true, false, beside, 15.8, 2340)
            assertEquals(0.0, f.slideTgtY, 1e-9)
            NavTurnTarget.point = here.destinationPoint(1000.0, 180.0)
            f.slideTarget(dpx, true, false, here, 15.8, 2340)
            val south = f.slideTgtY
            assertTrue(south < 0.0)
            // Off (heading-up, Zoom to the next turn off, or no turn): the middle.
            f.slideTarget(dpx, false, false, here, 15.8, 2340)
            assertEquals(0.0, f.slideTgtY, 0.0)
            f.slideTarget(dpx, true, false, here, 15.8, 2340)
            assertEquals(south, f.slideTgtY, 1e-9)
            NavTurnTarget.point = null
            f.slideTarget(dpx, true, false, here, 15.8, 2340)
            assertEquals(0.0, f.slideTgtY, 0.0)
        } finally {
            NavTurnTarget.point = null
        }
    }

    @Test fun `the slide eases in over about 1_2 s, never overshoots, and then rests`() {
        val f = northUpFramer()
        try {
            NavTurnTarget.point = here.destinationPoint(1000.0, 0.0)
            f.slideTarget(d0.toFloat(), true, false, here, 15.8, 2340)
            val tgt = f.slideTgtY
            var t = 0.0
            var last = 0.0
            var at95 = Double.NaN
            var frames = 0
            while (f.easeSlide(1.0 / 60)) {
                t += 1.0 / 60
                frames++
                assertTrue("never back", f.slideY >= last - 1e-9)
                assertTrue("never past", f.slideY <= tgt + 1e-9)
                if (at95.isNaN() && f.slideY >= 0.95 * tgt) at95 = t
                last = f.slideY
                assertTrue(frames < 600)
            }
            assertEquals(1.2, at95, 0.05)
            assertEquals(tgt, f.slideY, 0.0)
            assertTrue("rests within 2.5 s", t < 2.5)
            // At rest nothing moves, frame after frame: a parked drive draws nothing new.
            repeat(100) { assertFalse(f.easeSlide(1.0 / 60)) }
            // One long frame (a hitch) does not jump past the target.
            f.slideTarget(d0.toFloat(), false, false, here, 15.8, 2340)
            f.easeSlide(0.3)
            assertTrue(f.slideY in 0.0..tgt)
        } finally {
            NavTurnTarget.point = null
        }
    }

    @Test fun `the padding moves by twice the slide and is the old padding with none`() {
        val f = NavFramer()
        // No slide: the base padding and zero, to the bit.
        assertEquals(37.0, f.padLeft(37.0), 0.0)
        assertEquals(0.0, f.padRight(37.0), 0.0)
        assertEquals(1053.0, f.padTop(1053.0), 0.0)
        assertEquals(0.0, f.padBottom(1053.0), 0.0)
        assertEquals(0.0, f.padLeft(0.0), 0.0)
        assertTrue(1.0 / f.padRight(0.0) > 0.0) // +0.0, not -0.0
        // Re-attached from a camera slid 100 px left and 50 px up past the top padding's reach.
        f.seedSlide(doubleArrayOf(0.0, 0.0, 200.0, 100.0), 0.0, on = false)
        assertEquals(0.0, f.slideX, 0.0)
        val g = northUpFramer()
        try {
            NavTurnTarget.point = here.destinationPoint(1000.0, 0.0)
            g.slideTarget(d0.toFloat(), true, false, here, 15.8, 2340)
            g.seedSlide(doubleArrayOf(0.0, 0.0, 200.0, 100.0), 0.0, on = true)
            assertEquals(-100.0, g.slideX, 1e-9)
            assertEquals(-50.0, g.slideY, 1e-9)
            // The padding puts the arrow back where the live camera had it.
            assertEquals(0.0, g.padLeft(0.0), 1e-9)
            assertEquals(200.0, g.padRight(0.0), 1e-9)
            assertEquals(0.0, g.padTop(0.0), 1e-9)
            assertEquals(100.0, g.padBottom(0.0), 1e-9)
            // A slide down adds to the top padding.
            g.slideHome()
            while (g.easeSlide(1.0 / 60)) Unit
            assertEquals(1053.0 + 2 * 160 * d0, g.padTop(1053.0), 1e-6)
            assertEquals(0.0, g.padBottom(1053.0), 0.0)
            g.resetSlide()
            assertEquals(0.0, g.slideTgtY, 0.0)
            assertFalse(g.easeSlide(1.0 / 60))
        } finally {
            NavTurnTarget.point = null
        }
    }
}
