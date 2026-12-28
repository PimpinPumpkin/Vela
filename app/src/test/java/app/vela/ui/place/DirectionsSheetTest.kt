package app.vela.ui.place

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The route picker's three heights (SPEC 4.9c), in dp of a 720 x 1604 px screen at 1.75 px a dp. */
class DirectionsSheetTest {
    private val bar = 55f
    private val summary = 203f
    private val full = 768f

    /** [v] in dp/s, up is negative. */
    private fun release(from: Float, at: Float, v: Float) = routeSheetRelease(bar, summary, full, from, at, v)

    @Test fun `a slow pull down from the summary leaves the bar, a short one springs back`() {
        assertEquals(RouteStop.BAR, release(summary, 170f, 0f)) // a fifth of the 148 dp between them is 30
        assertEquals(RouteStop.SUMMARY, release(summary, 176f, 0f))
    }

    @Test fun `a slow pull up from the bar stops at the summary`() {
        assertEquals(RouteStop.SUMMARY, release(bar, 120f, 0f))
        assertEquals(RouteStop.SUMMARY, release(bar, 260f, 0f))
    }

    @Test fun `a long throw from the bar runs to the turn list`() {
        assertEquals(RouteStop.FULL, release(bar, 687f, -1878f))
    }

    @Test fun `a throw down from the turn list stops at the summary, a hard one goes on to the bar`() {
        assertEquals(RouteStop.SUMMARY, release(full, 600f, 1200f))
        assertEquals(RouteStop.BAR, release(full, 600f, 1800f))
        assertEquals("a throw is over 400 dp/s", RouteStop.FULL, release(full, 680f, 400f))
    }

    @Test fun `past an end there is nowhere to go`() {
        assertEquals(RouteStop.BAR, release(bar, 40f, 0f))
        assertEquals(RouteStop.FULL, release(full, 800f, -2000f))
    }

    @Test fun `the handle's tap steps up and comes back from the top`() {
        assertEquals(listOf(RouteStop.SUMMARY, RouteStop.FULL, RouteStop.SUMMARY), RouteStop.entries.map(::routeSheetTap))
    }

    @Test fun `the finger moves the sheet by its own way, between the bar and the end of the list`() {
        val s = RouteSheet(CoroutineScope(Job()), 1.75f)
        s.low = 260
        s.room = 900
        assertEquals(0f, s.at(), 0f)
        s.dragBy(-120f)
        assertEquals(120f, s.at(), 0f)
        s.dragBy(300f)
        assertEquals(-180f, s.at(), 0f)
        s.dragBy(300f)
        assertEquals(-260f, s.at(), 0f)
        s.dragBy(-5000f)
        assertEquals(900f, s.at(), 0f)
        assertTrue(!s.resting)
    }

    @Test fun `a list shorter than its room ends the sheet`() {
        val s = RouteSheet(CoroutineScope(Job()), 1.75f)
        s.room = 900
        s.content = 340
        s.dragBy(-5000f)
        assertEquals(340f, s.at(), 0f)
    }
}
