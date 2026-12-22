package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanIntroTest {
    @Test fun `the hull of a box and its shifted top keeps the outer corners only`() {
        // A 10 x 10 square with one corner inside, and the same square 4 up.
        val x = floatArrayOf(0f, 10f, 10f, 0f, 5f, 0f, 10f, 10f, 0f, 5f)
        val y = floatArrayOf(0f, 0f, 10f, 10f, 5f, -4f, -4f, 6f, 6f, 1f)
        val idx = IntArray(x.size + 2)
        val n = hullChain(x, y, x.size, IntArray(x.size), idx)
        val corners = (0 until n).map { x[idx[it]] to y[idx[it]] }.toSet()
        assertEquals(setOf(0f to -4f, 10f to -4f, 10f to 10f, 0f to 10f), corners)
    }

    @Test fun `a building climbs all the way and never sinks`() {
        assertEquals(0f, riseEase(0f), 1e-6f)
        assertEquals(1f, riseEase(1f), 1e-6f)
        for (i in 1..100) assertTrue(riseEase(i / 100f) >= riseEase((i - 1) / 100f))
    }

    @Test fun `the phases follow one another inside the whole`() {
        assertTrue(SCAN_DIM_MS > 0 && SCAN_RING_START_MS < SCAN_RING_END_MS)
        assertTrue(SCAN_RING_END_MS + SCAN_RISE_MS >= SCAN_FILL_MS) // the last building lands as the real ones return
        assertTrue(SCAN_FILL_MS + SCAN_FILL_FADE_MS <= SCAN_TOTAL_MS)
    }
}
