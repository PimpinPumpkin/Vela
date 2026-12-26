package app.vela.ui.place

import app.vela.ui.motion.VelaMotion
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Where a released sheet settles: the stops, the slow drag's share of the way and the throw. The cases are drags recorded in
 * Google Maps, which the one rule explains; the results list has its own share of the way (VelaMotion.LIST_COMMIT).
 */
class SheetSettleTargetTest {
    // The place sheet in dp: minimized 156, half 506, full 916.
    private val place = listOf(156f, 506f, 916f)
    // The results list's heights: the bar (0), half and full.
    private val list = listOf(0f, 579f, 761f)

    // dragDp is the FINGER's travel; the sheet moves it less the 8 dp touch slop, as on the phone.
    private fun settle(stops: List<Float>, from: Float, dragDp: Float, vDp: Float): Float {
        val moved = if (dragDp > 0f) (dragDp - 8f).coerceAtLeast(0f) else (dragDp + 8f).coerceAtMost(0f)
        val at = (from + moved).coerceIn(stops.min(), stops.max())
        return sheetSettleTarget(stops, from, at, vDp, if (stops === list) VelaMotion.LIST_COMMIT else VelaMotion.COMMIT)
    }

    @Test fun heldDragsCommitPastTheCommitFraction() {
        assertEquals(916f, settle(place, 506f, 165f, 0f)) // up 165 dp, held: full
        assertEquals(506f, settle(place, 506f, 60f, 0f)) // up 60 dp, held: back to half
        assertEquals(506f, settle(place, 506f, -60f, 0f)) // down 60 dp, held: back to half
        assertEquals(156f, settle(place, 506f, -137f, 0f)) // down 137 dp, held: minimized
        assertEquals(761f, settle(list, 579f, 60f, 0f)) // results up 60 dp (29%): full
        assertEquals(579f, settle(list, 579f, -137f, 0f)) // results down 137 dp (22% here, 24% in Google): half
    }

    @Test fun slowDragsBelowTheThrowSpeed() {
        assertEquals(506f, settle(place, 506f, 60f, -171f)) // 60 dp up at 171 dp/s: half
        assertEquals(506f, settle(place, 506f, 60f, -343f)) // 60 dp up at 343 dp/s: half
        assertEquals(916f, settle(place, 506f, 165f, -138f)) // 165 dp up at 138 dp/s: full
        assertEquals(506f, settle(place, 916f, -399f, 332f)) // full, 399 dp down slowly: half
        assertEquals(579f, settle(list, 761f, -399f, 332f)) // results full, 399 dp down slowly: half
        assertEquals(156f, settle(place, 506f, -385f, 321f)) // half, 385 dp down: minimized
        assertEquals(506f, settle(place, 506f, -60f, 370f)) // 60 dp down at 370 dp/s: half
    }

    @Test fun throwsMoveAStopFromWhereTheDragStarted() {
        assertEquals(916f, settle(place, 506f, 60f, -667f)) // 60 dp up at 667 dp/s: full
        assertEquals(156f, settle(place, 506f, -60f, 667f)) // 60 dp down at 667 dp/s: minimized
        assertEquals(579f, settle(list, 761f, -250f, 685f)) // results full, 250 dp at 685 dp/s: half
        assertEquals(0f, settle(list, 761f, -250f, 1389f)) // the same at 1389 dp/s: the bar
    }

    @Test fun aThrowNeverLeavesTheEnds() {
        assertEquals(916f, settle(place, 916f, 0f, -3000f))
        assertEquals(156f, settle(place, 156f, 0f, 3000f))
    }

    @Test fun unknownStartUsesTheCurrentHeight() {
        assertEquals(506f, sheetSettleTarget(place, from = Float.NaN, at = 520f, vDp = 0f))
    }

    @Test fun theLinesOfTheRuleItself() {
        val s = listOf(100f, 500f, 900f)
        // Slow: more than 20 % of the 400 dp to the neighbor.
        assertEquals(500f, sheetSettleTarget(s, 500f, 580f, 0f))
        assertEquals(900f, sheetSettleTarget(s, 500f, 581f, 0f))
        assertEquals(100f, sheetSettleTarget(s, 500f, 419f, 400f)) // 400 dp/s is still slow
        // Fast: the stop nearest to 0.3 s ahead, whatever the drag's start; it may be the one it came from, and two away.
        assertEquals(500f, sheetSettleTarget(s, 900f, 850f, 600f)) // 670 ahead
        assertEquals(900f, sheetSettleTarget(s, 900f, 850f, 401f)) // 730 ahead
        assertEquals(100f, sheetSettleTarget(s, 900f, 850f, 1900f)) // 280 ahead
    }

    @Test fun theScreenDarkensOverTheLastFifth() {
        assertEquals(0f, sheetDim(at = 820f, low = 500f, full = 900f), 0.0001f)
        assertEquals(31f / 255f / 2f, sheetDim(at = 860f, low = 500f, full = 900f), 0.0001f)
        assertEquals(31f / 255f, sheetDim(at = 900f, low = 500f, full = 900f), 0.0001f)
        assertEquals(0f, sheetDim(at = 100f, low = 500f, full = 900f), 0.0001f)
        assertEquals(0f, sheetDim(at = 500f, low = 500f, full = 500f), 0.0001f)
    }
}
