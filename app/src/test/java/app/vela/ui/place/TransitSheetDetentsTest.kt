package app.vela.ui.place

import org.junit.Assert.assertEquals
import org.junit.Test

/** Public transport / directions sheet 3-stop standards (LOW / MID / TOP). */
class TransitSheetDetentsTest {

    @Test fun `handle tap cycles low to mid to top and back to mid`() {
        // LOW (collapsed=true, atFull=false) -> MID (false, false)
        assertEquals(false to false, transitSheetTap(collapsed = true, atFull = false))
        // MID (collapsed=false, atFull=false) -> TOP (false, true)
        assertEquals(false to true, transitSheetTap(collapsed = false, atFull = false))
        // TOP (collapsed=false, atFull=true) -> MID (false, false)
        assertEquals(false to false, transitSheetTap(collapsed = false, atFull = true))
    }

    @Test fun `mid height hugs compact content without exceeding baseHalf`() {
        assertEquals(185f, transitMidHeightDp(baseHalf = 380f, naturalContentDp = 185f, hugContent = true), 0.01f)
        assertEquals(380f, transitMidHeightDp(baseHalf = 380f, naturalContentDp = 520f, hugContent = true), 0.01f)
        assertEquals(380f, transitMidHeightDp(baseHalf = 380f, naturalContentDp = 0f, hugContent = true), 0.01f)
        assertEquals(380f, transitMidHeightDp(baseHalf = 380f, naturalContentDp = 185f, hugContent = false), 0.01f)
    }

    @Test fun `settle steps cleanly across low, mid, and top`() {
        // Fling up from LOW lands on MID; fling up from MID lands on TOP.
        assertEquals(380f, transitSheetSettle(380f, 680f, current = 40f, naturalEnd = 300f, velocityDp = -900f, flingCommitDps = 500f), 0.01f)
        assertEquals(680f, transitSheetSettle(380f, 680f, current = 420f, naturalEnd = 650f, velocityDp = -900f, flingCommitDps = 500f), 0.01f)
        // Fling down from TOP lands on MID; fling down from MID lands on LOW.
        assertEquals(380f, transitSheetSettle(380f, 680f, current = 640f, naturalEnd = 420f, velocityDp = 900f, flingCommitDps = 500f), 0.01f)
        assertEquals(0f, transitSheetSettle(380f, 680f, current = 340f, naturalEnd = 100f, velocityDp = 900f, flingCommitDps = 500f), 0.01f)
        // Slow release picks nearest stop.
        assertEquals(380f, transitSheetSettle(380f, 680f, current = 410f, naturalEnd = 400f, velocityDp = 0f, flingCommitDps = 500f), 0.01f)
    }
}
