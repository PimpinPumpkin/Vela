package app.vela.core.data.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraMonitorLayoutTest {
    private fun g(n: Int, land: Boolean) = CameraMonitorLayout.grid(n, land).let { it.rows to it.cols }

    @Test fun gridPortrait() {
        assertEquals(1 to 1, g(1, false)); assertEquals(2 to 1, g(2, false)); assertEquals(2 to 2, g(3, false))
        assertEquals(2 to 2, g(4, false)); assertEquals(3 to 2, g(5, false)); assertEquals(3 to 2, g(6, false))
    }

    @Test fun gridLandscape() {
        assertEquals(1 to 2, g(2, true)); assertEquals(2 to 2, g(4, true)); assertEquals(2 to 3, g(5, true)); assertEquals(2 to 3, g(6, true))
    }

    @Test fun gridAlwaysHasRoom() {
        for (n in 1..6) for (l in listOf(false, true)) assert(CameraMonitorLayout.grid(n, l).let { it.rows * it.cols >= n })
    }

    @Test fun naturalGridIsRowsOfNaturalHeight() {
        val w = CameraMonitorLayout.natural(listOf(2f, 1f, 4f, 0.5f), false, -1, 104f, 500f, 4f, 10f)
        // 2 columns of 50: heights 25+10, 50+10 | 12.5+10, 50+10 (portrait source capped at its width)
        assertEquals(35f, w.boxes[0].h, 0.01f); assertEquals(60f, w.boxes[1].h, 0.01f); assertEquals(22.5f, w.boxes[2].h, 0.01f); assertEquals(60f, w.boxes[3].h, 0.01f)
        assertEquals(54f, w.boxes[1].x, 0.01f); assertEquals(64f, w.boxes[2].y, 0.01f); assertEquals(124f, w.height, 0.01f)
    }

    @Test fun naturalFocusPutsLargeOnTopAndAStripBeneath() {
        val w = CameraMonitorLayout.natural(listOf(2f, 2f, 2f, 2f), false, 1, 104f, 500f, 4f, 10f)
        assertEquals(104f, w.boxes[1].w, 0.01f); assertEquals(62f, w.boxes[1].h, 0.01f)
        assertEquals(0f, w.boxes[0].x, 0.01f); assertEquals(66f, w.boxes[0].y, 0.01f); assertEquals(32f, w.boxes[0].w, 0.01f)
        assertEquals(72f, w.boxes[3].x, 0.01f); assertEquals(104f, w.stripWidth, 0.01f); assertEquals(66f + 26f, w.height, 0.01f)
    }
}
