package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The followed drive camera's step rate ([DriveFramePacer], SPEC 4.7 Frame rate). */
class DriveFramePacerTest {
    /** Steps in one second of frames on a [hz] screen. */
    private fun steps(hz: Float, step: Long): Int {
        var last = 0L
        var n = 0
        for (i in 1..hz.toInt()) {
            val now = (i * 1e9 / hz).toLong()
            if (!DriveFramePacer.due(now - last, step, hz)) continue
            last = now
            n++
        }
        return n
    }

    @Test fun `the rate is a whole share of the screen's and never under the one asked`() {
        for ((hz, fps, want) in listOf(
            Triple(120f, 60.0, 60), Triple(120f, 30.0, 30), Triple(60f, 60.0, 60), Triple(60f, 30.0, 30),
            Triple(90f, 60.0, 90), Triple(90f, 30.0, 30), Triple(144f, 60.0, 72),
        )) assertEquals("$hz Hz at $fps", want, steps(hz, DriveFramePacer.stepNs(hz, fps)))
        assertEquals(0L, DriveFramePacer.stepNs(0f, 60.0))
    }

    @Test fun `little movement slows the steps after a second and any real movement brings them back`() {
        val p = DriveFramePacer()
        assertEquals(DriveFramePacer.stepNs(120f, 60.0), p.stepNs(120f, warm = false))
        repeat(50) { p.moved(30.0, 1 / 60.0) }
        assertFalse(p.slow)
        repeat(15) { p.moved(30.0, 1 / 60.0) }
        assertTrue(p.slow)
        assertEquals(DriveFramePacer.stepNs(120f, 30.0), p.stepNs(120f, warm = false))
        p.moved(50.0, 1 / 30.0) // between the two limits it stays as it is
        assertTrue(p.slow)
        p.moved(200.0, 1 / 30.0)
        assertFalse(p.slow)
    }

    @Test fun `a pinch keeps its rate on a warm phone and while little moves`() {
        val p = DriveFramePacer()
        repeat(70) { p.moved(10.0, 1 / 60.0) }
        assertTrue(p.slow)
        assertEquals(DriveFramePacer.stepNs(120f, DriveFramePacer.FPS_PINCH), p.stepNs(120f, warm = true, hand = true))
    }

    @Test fun `a warm phone gets the slow rate`() {
        assertEquals(DriveFramePacer.stepNs(120f, 30.0), DriveFramePacer().stepNs(120f, warm = true))
    }
}
