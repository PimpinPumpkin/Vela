package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnewayArrowDensityTest {
    @Test
    fun `fewer pieces carry an arrow farther out, every piece close in`() {
        assertEquals(listOf(6, 4, 2, 1), (16..19).map { OnewayArrowDensity.keepEvery(it) })
        assertEquals(1, OnewayArrowDensity.keepEvery(21))
        assertEquals(6, OnewayArrowDensity.keepEvery(12))
    }

    @Test
    fun `a piece is picked by its way id, not by its type digit`() {
        assertTrue(OnewayArrowDensity.keeps(121L, 4)) // way 12, type 1
        assertEquals(false, OnewayArrowDensity.keeps(131L, 4))
        assertTrue(OnewayArrowDensity.keeps(null, 4))
        val kept = (1L..600L).count { OnewayArrowDensity.keeps(it * 10 + 1, 6) }
        assertEquals(100, kept)
    }
}
