package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The route picker's time bubbles: each whole on the screen, none over another (SPEC 4.8). */
class RouteBubbleFitTest {
    private val visible = PxBox(24f, 24f, 976f, 776f)
    private val w = 200f
    private val h = 60f

    private fun down(x: Float) = List(9) { Px(x, 100f + it * 100f) }
    private fun ask(line: List<Px>, at: Int, corner: TailCorner) = BubbleAsk(line, at, corner, w, h)
    private fun fit(vararg asks: BubbleAsk, picked: Int = 0, blocked: List<PxBox> = emptyList()) =
        fitRouteBubbles(asks.toList(), visible, blocked, picked, 12f)
    private fun box(a: BubbleAsk, f: BubbleFit) = f.corner.box(a.line[f.at], w, h)

    @Test fun `the body lies on the far side of its tail`() {
        val p = Px(500f, 300f)
        assertEquals(PxBox(300f, 240f, 500f, 300f), TailCorner.BOTTOM_RIGHT.box(p, w, h))
        assertEquals(PxBox(500f, 240f, 700f, 300f), TailCorner.BOTTOM_LEFT.box(p, w, h))
        assertEquals(PxBox(300f, 300f, 500f, 360f), TailCorner.TOP_RIGHT.box(p, w, h))
        assertEquals(PxBox(500f, 300f, 700f, 360f), TailCorner.TOP_LEFT.box(p, w, h))
        assertEquals(TailCorner.TOP_LEFT, TailCorner.TOP_RIGHT.mirrored())
        assertEquals(TailCorner.TOP_LEFT, TailCorner.BOTTOM_LEFT.flipped())
    }

    @Test fun `a bubble that fits keeps its point and corner`() {
        assertEquals(BubbleFit(4, TailCorner.BOTTOM_RIGHT), fit(ask(down(500f), 4, TailCorner.BOTTOM_RIGHT)).single())
    }

    @Test fun `at the screen's edge it turns to the other side`() {
        assertEquals(BubbleFit(4, TailCorner.BOTTOM_RIGHT), fit(ask(down(950f), 4, TailCorner.BOTTOM_LEFT)).single())
        assertEquals(BubbleFit(4, TailCorner.BOTTOM_LEFT), fit(ask(down(50f), 4, TailCorner.BOTTOM_RIGHT)).single())
    }

    @Test fun `a point off the screen slides along the route until the bubble is whole`() {
        val a = ask(List(9) { Px(700f + it * 100f, 100f + it * 70f) }, 8, TailCorner.BOTTOM_RIGHT)
        val f = fit(a).single()
        assertEquals(1f, box(a, f).inside(visible), 1e-6f)
    }

    @Test fun `two routes side by side get bubbles with a gap, and the picked one stays`() {
        val a = ask(down(500f), 4, TailCorner.BOTTOM_LEFT)
        val b = ask(List(9) { Px(505f + maxOf(0, it - 4) * 60f, 100f + it * 100f) }, 4, TailCorner.BOTTOM_LEFT)
        val f = fit(a, b, picked = 0)
        assertEquals(4, f[0].at)
        val ra = box(a, f[0])
        val rb = box(b, f[1])
        assertTrue("$ra $rb", !ra.near(rb, 12f))
        assertEquals(1f, rb.inside(visible), 1e-6f)
    }

    @Test fun `another route's bubble takes the corner that is off the other line`() {
        val a = ask(listOf(Px(900f, 300f), Px(600f, 300f), Px(300f, 300f)), 1, TailCorner.TOP_RIGHT)
        val b = ask(listOf(Px(500f, 100f), Px(500f, 330f), Px(500f, 700f)), 2, TailCorner.BOTTOM_RIGHT)
        assertEquals(BubbleFit(1, TailCorner.TOP_LEFT), fit(a, b, picked = 1)[0])
    }

    @Test fun `the trip's ends stay in sight`() {
        val pin = PxBox(400f, 400f, 560f, 520f)
        val a = ask(down(500f), 4, TailCorner.BOTTOM_RIGHT)
        val f = fit(a, blocked = listOf(pin)).single()
        assertTrue(!box(a, f).near(pin, 0f))
    }

    @Test fun `with no room anywhere it still gets a place`() {
        val tiny = PxBox(0f, 0f, 10f, 10f)
        val f = fitRouteBubbles(listOf(ask(down(500f), 4, TailCorner.TOP_LEFT), ask(down(500f), 4, TailCorner.TOP_LEFT)), tiny, emptyList(), 0, 6f)
        assertEquals(2, f.size)
        assertEquals(0, fitRouteBubbles(emptyList(), visible, emptyList(), -1, 6f).size)
    }
}
