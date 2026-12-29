package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How often the browsed map is drawn under a gesture ([GesturePacer], SPEC 4.7, Nav camera). */
class GesturePacerTest {
    private val hz120 = 1e9 / 120
    private fun GesturePacer.pictures(ms: Double, n: Int = 40) = repeat(n) { drew((ms * 1e6).toLong()) }
    private fun GesturePacer.refreshes(hz: Float = 120f) = Math.round(stepNs(hz) * hz / 1e9).toInt()

    @Test fun `the last frame of a fling cannot restart pacing after release`() {
        val gate = MapDrawGate()
        val pace = GesturePace(gate, android.view.View(android.content.ContextWrapper(null)))
        pace.begin(followed = false)
        assertTrue(gate.underHand)
        pace.end()
        pace.stepped(1L)
        assertFalse(pace.on)
        assertFalse(gate.underHand)
        pace.begin(followed = false)
        assertNotNull(gate.drew)
    }

    @Test fun `only the Vela engine on a cool high refresh screen skips the gesture wait`() {
        for (hz in listOf(60f, 90f, 118.99f, 119f, 119.88f, 120f, 144f)) {
            val fps = GesturePacer.target(hz, warm = false, velaEngine = true)
            assertEquals(hz >= 119f, GesturePacer().stepNs(hz, fps) == 0L)
            assertEquals(60.0, GesturePacer.target(hz, warm = true, velaEngine = true), 0.0)
            assertEquals(60.0, GesturePacer.target(hz, warm = false, velaEngine = false), 0.0)
        }
    }

    @Test fun `the paced path targets sixty a second on a fast screen, and every refresh on a slow one`() {
        assertEquals(2, GesturePacer().refreshes(120f))
        assertEquals(1, GesturePacer().refreshes(90f))
        assertEquals(1, GesturePacer().refreshes(60f))
        assertEquals((2 * hz120).toLong(), GesturePacer().stepNs(120f))
    }

    @Test fun `a phone that cannot hold sixty gets forty, evenly`() {
        val p = GesturePacer()
        p.pictures(20.0)
        assertEquals(3, p.refreshes())
        p.pictures(60.0) // never under 40 a second: a longer wait would not help it
        assertEquals(3, p.refreshes())
    }

    @Test fun `a slow picture now and then does not change the pace`() {
        val p = GesturePacer()
        repeat(60) { p.drew(if (it % 10 == 0) 40_000_000L else 11_000_000L) }
        assertEquals(2, p.refreshes())
    }

    @Test fun `the pace comes back once there is room, and not on the edge of it`() {
        val p = GesturePacer()
        p.pictures(20.0)
        assertEquals(3, p.refreshes())
        p.pictures(14.0) // under a sixtieth of a second, but not by much
        assertEquals(3, p.refreshes())
        p.pictures(11.0)
        assertEquals(2, p.refreshes())
    }

    @Test fun `a sixty hertz screen is never slowed`() {
        val p = GesturePacer()
        p.pictures(30.0)
        assertEquals(1, p.refreshes(60f))
    }
}
