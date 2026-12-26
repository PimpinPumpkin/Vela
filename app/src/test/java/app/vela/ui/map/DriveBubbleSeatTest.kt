package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bubble of another route during a drive: where it stands and when it gives way (SPEC 4.6). */
class DriveBubbleSeatTest {
    private val visible = PxBox(20f, 200f, 700f, 1400f)
    private val spots = listOf(Px(360f, 600f), Px(360f, 660f), Px(360f, 720f))
    private fun seat(taken: List<PxBox> = emptyList(), now: BubbleFit? = null, spots: List<Px> = this.spots) =
        seatDriveBubble(spots, TailCorner.BOTTOM_RIGHT, 180f, 60f, visible, taken, 10f, now)

    @Test fun `with room it takes its first point and corner`() {
        assertEquals(BubbleFit(0, TailCorner.BOTTOM_RIGHT), seat())
    }

    @Test fun `it keeps off the turn's bubble by another corner, then another point`() {
        val turn = PxBox(200f, 480f, 340f, 640f)
        assertEquals(BubbleFit(0, TailCorner.BOTTOM_LEFT), seat(listOf(turn)))
        val wide = PxBox(100f, 480f, 700f, 640f)
        assertEquals(BubbleFit(1, TailCorner.TOP_RIGHT), seat(listOf(wide)))
    }

    @Test fun `the place it has stays while it is good`() {
        val now = BubbleFit(2, TailCorner.TOP_LEFT)
        assertEquals(now, seat(now = now))
        assertEquals(BubbleFit(0, TailCorner.BOTTOM_RIGHT), seat(listOf(PxBox(360f, 700f, 560f, 800f)), now))
    }

    @Test fun `it never lies across the edge, and with no place it has none`() {
        assertEquals(TailCorner.BOTTOM_LEFT, seat(spots = listOf(Px(60f, 600f)))!!.corner)
        assertNull(seat(listOf(visible)))
        assertNull(seat(spots = emptyList()))
    }

    @Test fun `it goes at once and comes back slowly`() {
        var s = DriveBubbleState(shown = false)
        s = s.next(good = true, moves = false, nowMs = 0)
        assertFalse(s.shown)
        s = s.next(true, false, 1_000)
        assertTrue(s.shown)
        s = s.next(false, false, 5_000)
        assertFalse(s.shown)
        s = s.next(true, false, 5_250)
        s = s.next(true, false, 6_500) // good for over a second, gone for one and a half
        assertFalse(s.shown)
        s = s.next(true, false, 8_000)
        assertTrue(s.shown)
    }

    @Test fun `a second move within a second makes it go instead`() {
        var s = DriveBubbleState(shown = true)
        s = s.next(true, true, 10_000)
        assertTrue(s.shown)
        assertFalse(s.next(true, true, 10_500).shown)
        assertTrue(s.next(true, true, 11_500).shown)
    }

    @Test fun `it does not come back while the camera zooms or turns`() {
        assertTrue(cameraSettled(16.0, 16.02, 359.0, 1.0, 1_000))
        assertFalse(cameraSettled(16.0, 16.5, 0.0, 0.0, 1_000))
        assertFalse(cameraSettled(16.0, 16.0, 0.0, 20.0, 1_000))
    }

    @Test fun `minutes are cut, not rounded`() {
        assertEquals(1, otherMinutes(90.0))
        assertEquals(1, otherMinutes(-119.0))
        assertEquals(0, otherMinutes(59.0))
    }
}
