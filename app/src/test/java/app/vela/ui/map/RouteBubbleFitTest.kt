package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun own(vararg asks: BubbleAsk, picked: Int = 0) = fitRouteBubbles(asks.toList(), visible, emptyList(), picked, 12f, apart = 32f)

    @Test fun `a route's bubble hangs on its own stretch, turned away from the other route`() {
        // Two routes share their way down to y 300 and up from y 700; between them b runs 200 px to the right of a.
        val a = ask(down(400f), 1, TailCorner.BOTTOM_LEFT)
        val b = ask(listOf(Px(400f, 100f), Px(400f, 200f), Px(400f, 300f), Px(600f, 400f), Px(600f, 500f), Px(600f, 600f), Px(400f, 700f), Px(400f, 800f)), 1, TailCorner.BOTTOM_LEFT)
        val f = own(a, b)
        assertTrue("${f[0]}", a.line[f[0].at].y in 400f..600f && !f[0].corner.left) // its body lies left of its line
        assertTrue("${f[1]}", b.line[f[1].at].x == 600f && f[1].corner.left)
        assertTrue(lengthInside(b.line, box(a, f[0])) == 0f && lengthInside(a.line, box(b, f[1])) == 0f)
        // Without the rule the point it asks for, on the shared way, is kept.
        assertEquals(1, fit(a, b)[0].at)
    }

    @Test fun `three routes keep their bubbles apart, each on its own line`() {
        fun bent(x: Float) = listOf(Px(500f, 60f), Px(500f, 160f), Px(x, 260f), Px(x, 360f), Px(x, 460f), Px(x, 560f), Px(500f, 660f), Px(500f, 740f))
        val asks = listOf(300f, 500f, 700f).map { ask(bent(it), 1, TailCorner.BOTTOM_LEFT) }
        val f = own(*asks.toTypedArray(), picked = 1)
        val boxes = asks.mapIndexed { i, a -> box(a, f[i]) }
        for (i in 0..2) for (j in 0 until i) assertTrue("${boxes[i]} ${boxes[j]}", !boxes[i].near(boxes[j], 12f))
        assertEquals(setOf(300f, 700f), setOf(asks[0].line[f[0].at].x, asks[2].line[f[2].at].x))
    }

    @Test fun `a route with no way of its own keeps the point it asks for`() {
        val a = ask(down(500f), 4, TailCorner.BOTTOM_RIGHT)
        assertEquals(BubbleFit(4, TailCorner.BOTTOM_RIGHT), own(a).single())
        assertEquals(4, own(a, ask(down(500f), 2, TailCorner.BOTTOM_LEFT))[0].at)
    }

    @Test fun `the length of a line in a box`() {
        val box = PxBox(100f, 100f, 200f, 200f)
        assertEquals(100f, lengthInside(listOf(Px(0f, 150f), Px(300f, 150f)), box), 1e-3f)
        assertEquals(0f, lengthInside(listOf(Px(0f, 50f), Px(300f, 50f)), box), 1e-3f)
        assertEquals(50f, lengthInside(listOf(Px(150f, 150f), Px(150f, 400f)), box), 1e-3f)
    }

    @Test fun `with no room anywhere it still gets a place`() {
        val tiny = PxBox(0f, 0f, 10f, 10f)
        val f = fitRouteBubbles(listOf(ask(down(500f), 4, TailCorner.TOP_LEFT), ask(down(500f), 4, TailCorner.TOP_LEFT)), tiny, emptyList(), 0, 6f)
        assertEquals(2, f.size)
        assertEquals(0, fitRouteBubbles(emptyList(), visible, emptyList(), -1, 6f).size)
    }

    @Test fun `a walk along the drive has no stretch of its own, one round a corner has`() {
        val road = listOf(Px(0f, 100f), Px(100f, 100f), Px(200f, 100f))
        assertFalse(runsApart(listOf(Px(0f, 105f), Px(100f, 105f), Px(200f, 105f)), listOf(road), 40f))
        assertTrue(runsApart(listOf(Px(0f, 100f), Px(100f, 300f), Px(200f, 100f)), listOf(road), 40f))
    }
}
